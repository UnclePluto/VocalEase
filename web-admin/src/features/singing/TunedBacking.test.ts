import { afterEach, describe, expect, it, vi } from 'vitest'

import { createPlaybackClock } from './PlaybackClock'
import { recordedPlaybackSpeedAt, songTimeAt } from './PlaybackTimeline'
import { hasPitchChanges, planTunedBacking, renderTunedBacking } from './TunedBacking'
import type { PlaybackAnchor, PlaybackMetadata } from './types'

const first: PlaybackAnchor = {
  recording_ms: 0, song_ms: 1000, track: 'accompaniment', playing: true, segment: 0, speed: .8, pitch_semitones: 3,
}
const metadata: PlaybackMetadata = {
  schema_version: 2, sample_rate: 48000, source_asset_id: 's', accompaniment_asset_id: 'a', reference_version: null, mode_changes: [],
  anchors: [
    first,
    { ...first, recording_ms: 1000, song_ms: 1800 },
    { ...first, recording_ms: 2000, song_ms: 2600, playing: false },
    { ...first, recording_ms: 2500, song_ms: 200, segment: 1, speed: 1.2, pitch_semitones: -3 },
    { ...first, recording_ms: 4500, song_ms: 2600, segment: 1, playing: false },
  ],
}

afterEach(() => { vi.unstubAllGlobals() })

describe('变调伴奏的本地时间轴', () => {
  it('正负变调独立于速度，偏移只加一次，暂停不占用伴奏，跨段回跳到新位置', () => {
    const input = structuredClone(metadata)
    const plan = planTunedBacking(input, 'a', -300)
    expect(input).toEqual(metadata)
    expect(hasPitchChanges(input)).toBe(true)
    expect(hasPitchChanges(plan.timeline)).toBe(false)
    const ratio = 2 ** (3 / 12)
    expect(plan.clips).toHaveLength(2)
    expect(plan.clips[0]).toMatchObject({ start: 0, source: .7, ratio })
    expect(plan.clips[1].source).toBeCloseTo(-.1)
    expect(plan.clips[1].ratio).toBeCloseTo(1 / ratio)
    expect(plan.clips[1].start).toBeCloseTo(1.6 / ratio)
    expect(plan.duration).toBeCloseTo(1.6 / ratio + 2.4 * ratio)
    expect(songTimeAt(1, plan.timeline)?.seconds).toBeCloseTo(.8 / ratio)
    expect(songTimeAt(2.1, plan.timeline)?.playing).toBe(false)
    expect(songTimeAt(2.1, plan.timeline)?.seconds).toBeCloseTo(1.6 / ratio)
    expect(songTimeAt(3.5, plan.timeline)?.seconds).toBeCloseTo(1.6 / ratio + 1.2 * ratio)
    expect(recordedPlaybackSpeedAt(3.5, plan.timeline)).toBeCloseTo(1.2 * ratio)
    expect(songTimeAt(5, plan.timeline)).toBeNull()
  })

  it('当前时钟拒绝未变调原文件，只让本地轨道以对应速率跟随，保留原始人声时钟', async () => {
    const patient = document.createElement('audio')
    const backing = document.createElement('audio')
    for (const el of [patient, backing]) {
      el.play = vi.fn().mockResolvedValue(undefined)
      el.pause = vi.fn()
    }
    const clock = createPlaybackClock(patient, null, backing, metadata)
    clock.setMode('combined')
    await clock.play()
    expect(backing.play).not.toHaveBeenCalled()
    const { timeline } = planTunedBacking(metadata, 'a', -300)
    clock.setFollowers(null, backing, timeline)
    clock.seek(1)
    expect(backing.play).toHaveBeenCalledOnce()
    expect(backing.playbackRate).toBeCloseTo(.8 / 2 ** .25)
    expect(backing.currentTime).toBeCloseTo(.8 / 2 ** .25)
    clock.seek(2.1)
    expect(backing.pause).toHaveBeenCalled()
    clock.seek(3.5)
    expect(backing.play).toHaveBeenCalledTimes(2)
    expect(backing.playbackRate).toBeCloseTo(1.2 * 2 ** .25)
    expect(patient.playbackRate).toBe(1)
    expect(patient.currentTime).toBe(3.5)
    clock.destroy()
  })

  it('在下载前拦截错绑资产、非法速度、无穷偏移、倒序时间戳与取消请求', async () => {
    const fetch = vi.fn()
    vi.stubGlobal('fetch', fetch)
    const controller = new AbortController()
    const run = (id: string, value: PlaybackMetadata, offset = 0) => renderTunedBacking('/private', id, value, offset, controller.signal)
    await expect(run('other', metadata)).rejects.toThrow()
    await expect(run('a', metadata, Infinity)).rejects.toThrow()
    for (const patch of [{ pitch_semitones: 7 }, { pitch_semitones: .2 }, { speed: NaN }, { speed: 2.1 }, { recording_ms: 1000 }]) {
      await expect(run('a', { ...metadata, anchors: [{ ...first, ...patch }, metadata.anchors[1]] })).rejects.toThrow()
    }
    controller.abort()
    await expect(run('a', metadata)).rejects.toThrow()
    expect(fetch).not.toHaveBeenCalled()
  })

  it('大文件和授权失败时不进入解码流程', async () => {
    const read = vi.fn()
    const fetch = vi.fn().mockResolvedValueOnce({ ok: false }).mockResolvedValueOnce({
      ok: true, headers: new Headers({ 'content-length': String(51 * 1024 * 1024) }), arrayBuffer: read,
    })
    vi.stubGlobal('fetch', fetch)
    const run = () => renderTunedBacking('/private', 'a', metadata, 0, new AbortController().signal)
    await expect(run()).rejects.toThrow()
    await expect(run()).rejects.toThrow()
    expect(read).not.toHaveBeenCalled()
  })
})

it('切换至人声时旧伴奏播放请求的异步拒绝不会让恢复的混播误报授权失败', async () => {
  const patient = document.createElement('audio')
  const backing = document.createElement('audio')
  const error = vi.fn()
  backing.addEventListener('error', error)
  patient.play = vi.fn().mockResolvedValue(undefined)
  patient.pause = backing.pause = vi.fn()
  let rejectPrior!: () => void
  backing.play = vi.fn().mockImplementationOnce(() => new Promise<void>((_, reject) => {
    rejectPrior = () => reject(new DOMException('播放已中断', 'AbortError'))
  })).mockResolvedValue(undefined)
  const { timeline } = planTunedBacking(metadata, 'a', 0)
  const clock = createPlaybackClock(patient, null, backing, timeline)
  clock.setMode('combined')
  await clock.play()
  clock.setMode('patient')
  clock.setMode('combined')
  rejectPrior()
  await Promise.resolve()
  expect(error).not.toHaveBeenCalled()
  expect(backing.play).toHaveBeenCalledTimes(2)
  clock.destroy()
})
