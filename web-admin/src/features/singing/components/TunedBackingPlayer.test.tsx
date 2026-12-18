import { fireEvent, render, screen, waitFor } from '@testing-library/react'
import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import * as tuning from '../TunedBacking'
import type { PlaybackMetadata } from '../types'
import { WaveformPlayer } from './WaveformPlayer'

const metadata: PlaybackMetadata = {
  schema_version: 2, sample_rate: 48000, source_asset_id: 's', accompaniment_asset_id: 'a', reference_version: null, mode_changes: [],
  anchors: [
    { recording_ms: 0, song_ms: 0, track: 'accompaniment', playing: true, segment: 0, speed: 1.2, pitch_semitones: 3 },
    { recording_ms: 10000, song_ms: 12000, track: 'accompaniment', playing: false, segment: 0, speed: 1.2, pitch_semitones: 3 },
  ],
}
const patientAudio = { assetId: 'patient', url: '/voice.wav' }
const accompaniment = { assetId: 'a', url: '/private' }
const media = { patientAudio, accompaniment, metadata, accompanimentOffsetMillis: 200 }
const result = { blob: new Blob(['wav']), timeline: tuning.planTunedBacking(metadata, 'a', 200).timeline }
const props = { waveFactory: () => ({ addRegion: vi.fn(), destroy: vi.fn() }), events: [] }
const create = vi.fn(() => 'blob:tuned')
const revoke = vi.fn()
beforeEach(() => {
  vi.spyOn(tuning, 'supportsTunedBacking').mockReturnValue(true)
  vi.stubGlobal('URL', class extends URL { static createObjectURL = create; static revokeObjectURL = revoke })
})
afterEach(() => {
  vi.unstubAllGlobals()
  vi.restoreAllMocks()
  vi.clearAllMocks()
})

it('生成期间及失败时仅有人声元素；刷新后只加载本次变调文件，保留进度并释放临时资源', async () => {
  const renderBacking = vi.spyOn(tuning, 'renderTunedBacking').mockRejectedValueOnce(new Error('过期')).mockResolvedValueOnce(result)
  const refresh = vi.fn().mockResolvedValue('/fresh')
  const view = render(<WaveformPlayer {...props} media={media} onRefreshMedia={refresh} />)
  const patient = view.container.querySelector('audio')!
  patient.currentTime = 4
  expect(view.container.querySelectorAll('audio')).toHaveLength(1)
  const retry = await screen.findByRole('button', { name: '重试调音伴奏' })
  expect(screen.getByRole('tab', { name: '人声 + 伴奏' })).toBeDisabled()
  expect(view.container.querySelectorAll('audio')).toHaveLength(1)
  fireEvent.click(retry)
  await screen.findByText('伴奏已按录制音调和速度调整')
  const [samePatient, local] = view.container.querySelectorAll('audio')
  expect(refresh).toHaveBeenCalledWith('a')
  expect(renderBacking).toHaveBeenLastCalledWith('/fresh', 'a', metadata, 200, expect.any(AbortSignal))
  expect(samePatient).toBe(patient)
  expect(patient.currentTime).toBe(4)
  expect(local).toHaveAttribute('src', 'blob:tuned')
  expect(local.preservesPitch).toBe(true)
  expect(local.currentTime).toBeCloseTo(4 * 1.2 / 2 ** .25)
  expect(screen.getByRole('tab', { name: '人声 + 伴奏' })).toHaveAttribute('aria-selected', 'true')
  view.unmount()
  expect(revoke).toHaveBeenCalledWith('blob:tuned')
})

it('绑定发生变化即取消旧渲染，错绑、手动未校准和浏览器不支持时不处理原调伴奏', async () => {
  const renderBacking = vi.spyOn(tuning, 'renderTunedBacking').mockResolvedValue(result)
  const view = render(<WaveformPlayer {...props} media={media} />)
  const signal = renderBacking.mock.calls[0][4]
  view.rerender(<WaveformPlayer {...props} media={{ ...media, accompaniment: { ...accompaniment, assetId: 'other' } }} />)
  expect(signal.aborted).toBe(true)
  view.rerender(<WaveformPlayer {...props} media={{ ...media, manualAccompaniment: true }} />)
  vi.spyOn(tuning, 'supportsTunedBacking').mockReturnValue(false)
  view.rerender(<WaveformPlayer {...props} media={media} />)
  await waitFor(() => expect(screen.getByRole('tab', { name: '人声 + 伴奏' })).toBeDisabled())
  expect(renderBacking).toHaveBeenCalledTimes(1)
  expect(create).not.toHaveBeenCalled()
  expect(view.container.querySelectorAll('audio')).toHaveLength(1)
})

it('手动未校准的混播选择只适用于用户点选的那条伴奏', () => {
  const manual = { patientAudio, accompaniment, manualAccompaniment: true }
  const view = render(<WaveformPlayer {...props} media={manual} />)
  fireEvent.click(screen.getByRole('tab', { name: '人声 + 伴奏' }))
  expect(screen.getByRole('tab', { name: '人声 + 伴奏' })).toHaveAttribute('aria-selected', 'true')
  view.rerender(<WaveformPlayer {...props} media={{ ...manual, accompaniment: { assetId: 'b', url: '/other' } }} />)
  expect(screen.getByRole('tab', { name: '人声' })).toHaveAttribute('aria-selected', 'true')
})
