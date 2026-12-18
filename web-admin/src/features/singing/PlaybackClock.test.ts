import { describe, expect, it, vi } from 'vitest'

import { createPlaybackClock } from './PlaybackClock'
import type { PlaybackMetadata } from './types'

it('变速录制的伴奏按录制时速度跟随，人声和视频保留原速度',async()=>{
 const audio=document.createElement('audio'),video=document.createElement('video'),backing=document.createElement('audio')
 for(const node of [audio,video,backing])Object.defineProperty(node,'play',{value:vi.fn().mockResolvedValue(undefined)})
 const metadata:PlaybackMetadata={schema_version:2,sample_rate:48000,source_asset_id:'s',accompaniment_asset_id:'a',reference_version:null,mode_changes:[],anchors:[
  {recording_ms:0,song_ms:0,track:'accompaniment',playing:true,segment:0,speed:.8},
  {recording_ms:2000,song_ms:1600,track:'accompaniment',playing:false,segment:0,speed:.8},
 ]}
 const clock=createPlaybackClock(audio,video,backing,metadata)
 clock.setMode('combined');audio.currentTime=1;await clock.play()
 expect(backing.currentTime).toBe(.8);expect(backing.playbackRate).toBe(.8)
 expect(video.playbackRate).toBe(1);expect(audio.playbackRate).toBe(1)
 clock.destroy()
})

describe('PlaybackClock', () => {
  it('uses audio as the single clock and corrects a drifting video', async () => {
    const audio = document.createElement('audio')
    const video = document.createElement('video')
    Object.defineProperty(audio, 'currentTime', { value: 12, writable: true })
    Object.defineProperty(video, 'currentTime', { value: 10, writable: true })
    Object.defineProperty(audio, 'play', { value: vi.fn().mockResolvedValue(undefined) })
    Object.defineProperty(video, 'play', { value: vi.fn().mockResolvedValue(undefined) })
    const clock = createPlaybackClock(audio, video)

    await clock.play()
    audio.dispatchEvent(new Event('timeupdate'))

    expect(video.currentTime).toBe(12)
    expect(video.play).toHaveBeenCalledOnce()
    clock.destroy()
  })

  it('does not loop autoplay rejections', async () => {
    const audio = document.createElement('audio')
    Object.defineProperty(audio, 'play', { value: vi.fn().mockRejectedValue(new DOMException('blocked', 'NotAllowedError')) })
    const clock = createPlaybackClock(audio)
    await expect(clock.play()).rejects.toMatchObject({ name: 'NotAllowedError' })
    expect(audio.play).toHaveBeenCalledOnce()
    clock.destroy()
  })
})

 it('combinedModePlaysBoundAccompanimentOnlyAndKeepsPatientPosition',async()=>{
 const audio=document.createElement('audio'),video=document.createElement('video'),backing=document.createElement('audio')
 for(const media of [audio,video,backing]){Object.defineProperty(media,'play',{value:vi.fn().mockResolvedValue(undefined)});Object.defineProperty(media,'pause',{value:vi.fn()})}
 const metadata={schema_version:1 as const,sample_rate:48000,source_asset_id:'s',accompaniment_asset_id:'a',reference_version:null,mode_changes:[],anchors:[{recording_ms:0,song_ms:56000,track:'accompaniment' as const,playing:true,segment:0},{recording_ms:1000,song_ms:57000,track:'accompaniment' as const,playing:false,segment:0},{recording_ms:3000,song_ms:57000,track:'accompaniment' as const,playing:false,segment:0}]}
 const clock=createPlaybackClock(audio,video,backing,metadata)
 clock.setMode('combined');await clock.play()
 expect(video.muted).toBe(true);expect(backing.currentTime).toBe(56);expect(backing.play).toHaveBeenCalled()
 audio.currentTime=2;audio.dispatchEvent(new Event('timeupdate'))
 expect(backing.currentTime).toBe(57);expect(backing.pause).toHaveBeenCalled()
 clock.setMode('patient');expect(audio.currentTime).toBe(2);clock.destroy()
 })

it('verifiedBackingOffsetMapsCanonicalSongClock',async()=>{
  const audio=document.createElement('audio'),backing=document.createElement('audio')
  for(const node of [audio,backing]) Object.defineProperty(node,'play',{value:vi.fn().mockResolvedValue(undefined)})
  const metadata={schema_version:1 as const,sample_rate:48000,source_asset_id:'s',accompaniment_asset_id:'a',reference_version:null,mode_changes:[],anchors:[{recording_ms:0,song_ms:1000,track:'source' as const,playing:true,segment:0},{recording_ms:1000,song_ms:2000,track:'source' as const,playing:false,segment:0}]}
  const clock=createPlaybackClock(audio,null,backing,metadata,2000)
  clock.setMode('combined');await clock.play()
  expect(backing.currentTime).toBe(3)
  clock.destroy()
})
