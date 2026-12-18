import type { PlaybackMetadata } from '../types'
const metadata: PlaybackMetadata={schema_version:1,sample_rate:48000,source_asset_id:'s',accompaniment_asset_id:'a',reference_version:null,mode_changes:[],anchors:[{recording_ms:0,song_ms:0,track:'accompaniment',playing:true,segment:0},{recording_ms:60000,song_ms:60000,track:'accompaniment',playing:false,segment:0}]}
import { act, fireEvent, render as renderRaw, screen, waitFor } from '@testing-library/react'
import { describe, expect, it, vi } from 'vitest'

import { WaveformPlayer } from './WaveformPlayer'
import { ConfigProvider } from 'antd'
import type { ReactElement } from 'react'

// 与 AppProviders 的测试主题一致：jsdom 不会派发 CSS 动画结束事件。
const render = (ui: ReactElement) => renderRaw(ui, { wrapper: ({ children }) => <ConfigProvider theme={{ token: { motion: false } }}>{children}</ConfigProvider> })

describe('WaveformPlayer', () => {
  it('升降调演唱回看使用原始人声，避免叠加未升降调的伴奏', () => {
    const tuned:PlaybackMetadata={...metadata,schema_version:2,anchors:metadata.anchors.map(anchor=>({...anchor,pitch_semitones:2}))}
    render(<WaveformPlayer media={{mixed:{assetId:'audio',url:'/audio.mp3'},accompaniment:{assetId:'backing',url:'/backing.mp3'},metadata:tuned}} events={[]} waveFactory={()=>({addRegion:vi.fn(),destroy:vi.fn()})} />)
    expect(screen.getByRole('tab',{name:'人声 + 伴奏'})).toBeDisabled()
    expect(screen.getByRole('tab',{name:'人声'})).toHaveAttribute('aria-selected','true')
    expect(screen.getByText('本次演唱调整过音调，回看播放原始人声。')).toBeInTheDocument()
  })
  it('禁用未产出的分轨，为每个嗳气事件建立区域，且不伪造分轨', () => {
    const addRegion = vi.fn()
    render(<WaveformPlayer media={{ mixed: { assetId: 'audio', url: '/audio.mp3' } }} events={[12.4, 88.2]} waveFactory={() => ({ addRegion, destroy: vi.fn() })} />)
    expect(screen.getByRole('tab', { name: '人声' })).toBeEnabled()
    expect(screen.queryByRole('tab', { name: '仅伴奏' })).not.toBeInTheDocument()
    expect(screen.getByRole('tab', { name: '人声 + 伴奏' })).toBeDisabled()
    expect(screen.queryByRole('heading', {name:'演唱回放'})).not.toBeInTheDocument()
    expect(addRegion).toHaveBeenCalledTimes(2)
    expect(screen.queryByText(/缺少可用伴奏/)).not.toBeInTheDocument()
    expect(screen.queryByText('仅人声正在播放')).not.toBeInTheDocument()
  })

  it('简化回放控制仍可播放且卸载释放媒体资源', async () => {
    const seek = vi.fn(); const destroy = vi.fn(); const visualizer = { start: vi.fn(), stop: vi.fn(), destroy: vi.fn() }
    const view = render(<WaveformPlayer media={{ mixed: { assetId: 'audio', url: '/audio.mp3' } }} events={[12]} waveFactory={() => ({ addRegion: vi.fn(), destroy, seek })} visualizerFactory={() => visualizer} />)
    expect(screen.queryByRole('button', { name: '跳转至 12 秒' })).not.toBeInTheDocument()
    const audio = view.container.querySelector('audio')!
    Object.defineProperty(audio, 'play', { value: vi.fn().mockResolvedValue(undefined) })
    fireEvent.click(screen.getByRole('button', { name: '播放' }))
    await waitFor(() => expect(visualizer.start).toHaveBeenCalledOnce())
    view.unmount()
    expect(destroy).toHaveBeenCalledOnce()
    expect(visualizer.destroy).toHaveBeenCalledOnce()
  })

  it('播放时钟真实驱动指标回调，漂移视频只跟随音频', async () => {
    const onTime = vi.fn()
    const { container } = render(<WaveformPlayer media={{ mixed: { assetId: 'audio', url: '/audio.mp3' }, video: { assetId: 'video', url: '/video.mp4' } }} events={[]} onTime={onTime} waveFactory={() => ({ addRegion: vi.fn(), destroy: vi.fn() })} />)
    const audio = container.querySelector('audio')!; const video = container.querySelector('video')!
    Object.defineProperty(audio, 'currentTime', { value: 4, writable: true }); Object.defineProperty(video, 'currentTime', { value: 1, writable: true })
    fireEvent.timeUpdate(audio)
    expect(onTime).toHaveBeenLastCalledWith(4)
    expect(video.currentTime).toBe(4)
  })

  it('每个资产仅受控刷新一次，401、403 与媒体错误均保留稳定错误和重试入口', async () => {
    const refresh = vi.fn().mockRejectedValue(Object.assign(new Error('授权失效'), { requestId: 'media-403' }))
    const { container } = render(<WaveformPlayer media={{ mixed: { assetId: 'audio', url: '/audio.mp3' } }} events={[]} onRefreshMedia={refresh} waveFactory={() => ({ addRegion: vi.fn(), destroy: vi.fn() })} />)
    const audio = container.querySelector('audio')!
    fireEvent.error(audio); fireEvent.error(audio)
    await waitFor(() => expect(refresh).toHaveBeenCalledTimes(1))
    expect(await screen.findByText('授权失效')).toBeInTheDocument()
    expect(screen.getByText('授权失效').closest('.ant-message')).not.toBeNull()
    expect(container.querySelector('.media-playback-error')).toBeNull()
    expect(screen.getByText('请求编号：media-403')).toBeInTheDocument()
    await screen.findByRole('button', { name: '重试媒体授权' })
  })

  it('旧会话刷新完成后不会覆盖新的媒体 URL', async () => {
    let resolveOld!: (url: string) => void
    const oldRefresh = vi.fn(() => new Promise<string>((resolve) => { resolveOld = resolve }))
    const waveFactory = () => ({ addRegion: vi.fn(), destroy: vi.fn() })
    const view = render(<WaveformPlayer media={{ mixed: { assetId: 'old', url: '/old.mp3' } }} events={[]} onRefreshMedia={oldRefresh} waveFactory={waveFactory} />)
    fireEvent.error(view.container.querySelector('audio')!)
    view.rerender(<WaveformPlayer media={{ mixed: { assetId: 'new', url: '/new.mp3' } }} events={[]} onRefreshMedia={vi.fn().mockResolvedValue('/newer.mp3')} waveFactory={waveFactory} />)
    resolveOld('/stale.mp3')
    await Promise.resolve()
    expect(view.container.querySelector('audio')!.getAttribute('src')).toBe('/new.mp3')
  })

  it('播放被浏览器拒绝时保持暂停并提示用户点击', async () => {
    const { container } = render(<WaveformPlayer media={{ mixed: { assetId: 'audio', url: '/audio.mp3' } }} events={[]} waveFactory={() => ({ addRegion: vi.fn(), destroy: vi.fn() })} />)
    const audio = container.querySelector('audio')!
    Object.defineProperty(audio, 'play', { value: vi.fn().mockRejectedValue(new DOMException('blocked', 'NotAllowedError')) })
    fireEvent.click(screen.getByRole('button', { name: '播放' }))
    expect(await screen.findByText(/浏览器阻止自动播放/)).toBeInTheDocument()
    expect(screen.getByRole('button', { name: '播放' })).toBeInTheDocument()
  })

  it('录像加载失败且刷新失败时降级为音频，不影响回放主时钟', async () => {
    const refresh = vi.fn().mockRejectedValue(new Error('录像授权失败'))
    const { container } = render(<WaveformPlayer media={{ mixed: { assetId: 'audio', url: '/audio.mp3' }, video: { assetId: 'video', url: '/video.mp4' } }} events={[]} onRefreshMedia={refresh} waveFactory={() => ({ addRegion: vi.fn(), destroy: vi.fn() })} />)
    fireEvent.error(container.querySelector('video')!)
    expect(await screen.findByText('暂无可播放录像')).toBeInTheDocument()
    expect(container.querySelector('audio')).toBeInTheDocument()
  })

  it('WaveSurfer error 也只触发一次授权刷新并在卸载时取消监听', async () => {
    let waveError!: () => void
    const unsubscribe = vi.fn(); const refresh = vi.fn().mockResolvedValue('/fresh.mp3')
    const view = render(<WaveformPlayer media={{ mixed: { assetId: 'audio', url: '/audio.mp3' } }} events={[]} onRefreshMedia={refresh} waveFactory={() => ({ addRegion: vi.fn(), destroy: vi.fn(), onError: (listener) => { waveError = listener; return unsubscribe } })} />)
    await act(async () => { waveError(); waveError(); await Promise.resolve() })
    await waitFor(() => expect(refresh).toHaveBeenCalledTimes(1))
    view.unmount()
    expect(unsubscribe).toHaveBeenCalledTimes(2)
  })

  it('授权 URL 刷新后替换 audio DOM，避免同一元素二次创建 MediaElementSource', async () => {
    const refresh = vi.fn().mockResolvedValue('/fresh.mp3')
    const view = render(<WaveformPlayer media={{ mixed: { assetId: 'audio', url: '/old.mp3' } }} events={[]} onRefreshMedia={refresh} waveFactory={() => ({ addRegion: vi.fn(), destroy: vi.fn() })} />)
    const oldAudio = view.container.querySelector('audio')!
    fireEvent.error(oldAudio)
    await waitFor(() => expect(view.container.querySelector('audio')).not.toBe(oldAudio))
    expect(view.container.querySelector('audio')).toHaveAttribute('src', '/fresh.mp3')
  })

  it('音频自动刷新成功后再次失败会提示配额用尽，并允许手动刷新清错', async () => {
    const refresh = vi.fn().mockResolvedValueOnce('/fresh.mp3').mockResolvedValueOnce('/manual.mp3')
    const view = render(<WaveformPlayer media={{ mixed: { assetId: 'audio', url: '/old.mp3' } }} events={[]} onRefreshMedia={refresh} waveFactory={() => ({ addRegion: vi.fn(), destroy: vi.fn() })} />)
    fireEvent.error(view.container.querySelector('audio')!)
    await waitFor(() => expect(view.container.querySelector('audio')).toHaveAttribute('src', '/fresh.mp3'))

    fireEvent.error(view.container.querySelector('audio')!)

    expect(await screen.findByText('授权自动刷新次数已用尽，请手动重试。')).toBeInTheDocument()
    expect(refresh).toHaveBeenCalledTimes(1)
    fireEvent.click(screen.getByRole('button', { name: '重试媒体授权' }))
    await waitFor(() => expect(view.container.querySelector('audio')).toHaveAttribute('src', '/manual.mp3'))
    await waitFor(() => expect(screen.queryByText('授权自动刷新次数已用尽，请手动重试。')).not.toBeInTheDocument())
  })

  it('同一资产连续手动重试时只有最新一代响应可以更新 URL', async () => {
    let resolveFirstManual!: (url: string) => void
    let resolveSecondManual!: (url: string) => void
    const refresh = vi.fn()
      .mockRejectedValueOnce(new Error('初次授权失败'))
      .mockImplementationOnce(() => new Promise<string>((resolve) => { resolveFirstManual = resolve }))
      .mockImplementationOnce(() => new Promise<string>((resolve) => { resolveSecondManual = resolve }))
    const view = render(<WaveformPlayer media={{ mixed: { assetId: 'audio', url: '/old.mp3' } }} events={[]} onRefreshMedia={refresh} waveFactory={() => ({ addRegion: vi.fn(), destroy: vi.fn() })} />)
    fireEvent.error(view.container.querySelector('audio')!)
    const retry = await screen.findByRole('button', { name: '重试媒体授权' })

    act(() => {
      retry.dispatchEvent(new MouseEvent('click', { bubbles: true }))
      retry.dispatchEvent(new MouseEvent('click', { bubbles: true }))
    })
    expect(refresh).toHaveBeenCalledTimes(3)
    await act(async () => { resolveSecondManual('/newest.mp3'); await Promise.resolve() })
    await waitFor(() => expect(view.container.querySelector('audio')).toHaveAttribute('src', '/newest.mp3'))
    await act(async () => { resolveFirstManual('/stale.mp3'); await Promise.resolve() })

    expect(view.container.querySelector('audio')).toHaveAttribute('src', '/newest.mp3')
    await waitFor(() => expect(screen.queryByText('初次授权失败')).not.toBeInTheDocument())
  })

  it('自动刷新与手动重试交错时忽略较晚返回的旧自动响应', async () => {
    let resolveAuto!: (url: string) => void
    let resolveManual!: (url: string) => void
    const refresh = vi.fn()
      .mockImplementationOnce(() => new Promise<string>((resolve) => { resolveAuto = resolve }))
      .mockImplementationOnce(() => new Promise<string>((resolve) => { resolveManual = resolve }))
    const view = render(<WaveformPlayer media={{ mixed: { assetId: 'audio', url: '/old.mp3' } }} events={[]} onRefreshMedia={refresh} waveFactory={() => ({ addRegion: vi.fn(), destroy: vi.fn() })} />)
    const audio = view.container.querySelector('audio')!
    fireEvent.error(audio)
    fireEvent.error(audio)
    fireEvent.click(await screen.findByRole('button', { name: '重试媒体授权' }))

    await act(async () => { resolveManual('/manual.mp3'); await Promise.resolve() })
    await waitFor(() => expect(view.container.querySelector('audio')).toHaveAttribute('src', '/manual.mp3'))
    await act(async () => { resolveAuto('/auto-stale.mp3'); await Promise.resolve() })

    expect(view.container.querySelector('audio')).toHaveAttribute('src', '/manual.mp3')
  })

  it('录像自动刷新成功后再次失败同样提示配额用尽，手动刷新恢复录像', async () => {
    const refresh = vi.fn().mockResolvedValueOnce('/video-fresh.mp4').mockResolvedValueOnce('/video-manual.mp4')
    const view = render(<WaveformPlayer media={{ mixed: { assetId: 'audio', url: '/audio.mp3' }, video: { assetId: 'video', url: '/video-old.mp4' } }} events={[]} onRefreshMedia={refresh} waveFactory={() => ({ addRegion: vi.fn(), destroy: vi.fn() })} />)
    fireEvent.error(view.container.querySelector('video')!)
    await waitFor(() => expect(view.container.querySelector('video')).toHaveAttribute('src', '/video-fresh.mp4'))

    fireEvent.error(view.container.querySelector('video')!)

    expect(await screen.findByText('授权自动刷新次数已用尽，请手动重试。')).toBeInTheDocument()
    expect(screen.getByText('暂无可播放录像')).toBeInTheDocument()
    expect(refresh).toHaveBeenCalledTimes(1)
    fireEvent.click(screen.getByRole('button', { name: '重试媒体授权' }))
    await waitFor(() => expect(view.container.querySelector('video')).toHaveAttribute('src', '/video-manual.mp4'))
  })

  it('录像失败后手动重试成功会恢复录像元素', async () => {
    const refresh = vi.fn().mockRejectedValueOnce(new Error('录像失败')).mockResolvedValueOnce('/video-fresh.mp4')
    const view = render(<WaveformPlayer media={{ mixed: { assetId: 'audio', url: '/audio.mp3' }, video: { assetId: 'video', url: '/video.mp4' } }} events={[]} onRefreshMedia={refresh} waveFactory={() => ({ addRegion: vi.fn(), destroy: vi.fn() })} />)
    fireEvent.error(view.container.querySelector('video')!)
    await screen.findByText('暂无可播放录像')
    fireEvent.click(await screen.findByRole('button', { name: '重试媒体授权' }))
    await waitFor(() => expect(view.container.querySelector('video')).toHaveAttribute('src', '/video-fresh.mp4'))
  })

  it('切换患者人声模式保持同一主音频节点和进度', async () => {
    const view = render(<WaveformPlayer media={{ mixed: { assetId: 'mix', url: '/mix.mp3' }, accompaniment: { assetId: 'backing', url: '/backing.mp3' }, metadata }} events={[]} waveFactory={() => ({ addRegion: vi.fn(), destroy: vi.fn() })} />)
    const first = view.container.querySelector('audio')!
    Object.defineProperty(first, 'currentTime', { value: 12, writable: true })
    fireEvent.click(screen.getByRole('tab', { name: '人声' }))
    await waitFor(() => expect(view.container.querySelector('audio')).toBe(first))
    expect(view.container.querySelector('audio')!.currentTime).toBe(12)
    expect(screen.getByRole('tab', { name: '人声' })).toHaveAttribute('aria-selected', 'true')
  })
  it('伴奏授权迟到时默认组合模式，用户选择人声后仍尊重选择',()=>{
    const waveFactory=()=>({addRegion:vi.fn(),destroy:vi.fn()}),events:number[]=[]
    const patient={assetId:'patient',url:'/patient.wav'},backing={assetId:'backing',url:'/backing.wav'}
    const view=render(<WaveformPlayer media={{patientAudio:patient,metadata}} events={events} waveFactory={waveFactory}/>)
    expect(screen.getByRole('tab',{name:'人声'})).toHaveAttribute('aria-selected','true')
    view.rerender(<WaveformPlayer media={{patientAudio:patient,accompaniment:backing,metadata}} events={events} waveFactory={waveFactory}/>)
    expect(screen.getByRole('tab',{name:'人声 + 伴奏'})).toHaveAttribute('aria-selected','true')
    fireEvent.click(screen.getByRole('tab',{name:'人声'}))
    view.rerender(<WaveformPlayer media={{patientAudio:patient,accompaniment:backing,metadata}} events={events} waveFactory={waveFactory}/>)
    expect(screen.getByRole('tab',{name:'人声'})).toHaveAttribute('aria-selected','true')
  })
  it('跟随授权迟到与刷新不暂停患者节点或重建分析器',async()=>{
    vi.spyOn(HTMLMediaElement.prototype,'play').mockResolvedValue(undefined)
    const events:number[]=[],waveFactory=()=>({addRegion:vi.fn(),destroy:vi.fn()})
    const visualizer={start:vi.fn(),stop:vi.fn(),destroy:vi.fn()}
    const patient={assetId:'patient',url:'/patient.wav'}
    const view=render(<WaveformPlayer media={{patientAudio:patient,metadata}} events={events} waveFactory={waveFactory} visualizerFactory={()=>visualizer}/>)
    const first=view.container.querySelector('audio')!,pause=vi.fn()
    Object.defineProperty(first,'play',{value:vi.fn().mockResolvedValue(undefined)})
    Object.defineProperty(first,'pause',{value:pause})
    first.currentTime=12
    fireEvent.click(screen.getByRole('button',{name:'播放'}))
    await screen.findByRole('button',{name:'暂停'})
    for(const url of ['/video.mp4','/fresh-video.mp4']) {
      view.rerender(<WaveformPlayer media={{patientAudio:patient,metadata,video:{assetId:'video',url},accompaniment:{assetId:'backing',url:'/backing.wav'}}} events={events} waveFactory={waveFactory} visualizerFactory={()=>visualizer}/>)
      expect(view.container.querySelector('audio')).toBe(first)
      expect(pause).not.toHaveBeenCalled()
      expect(visualizer.destroy).not.toHaveBeenCalled()
      expect(screen.getByRole('button',{name:'暂停'})).toBeInTheDocument()
    }
  })

  it('患者授权刷新在新节点加载后恢复进度和主动选择的人声模式',async()=>{
    const play=vi.spyOn(HTMLMediaElement.prototype,'play').mockResolvedValue(undefined)
    const events:number[]=[],waveFactory=()=>({addRegion:vi.fn(),destroy:vi.fn()})
    const visualizer={start:vi.fn(),stop:vi.fn(),destroy:vi.fn()}
    const refresh=vi.fn().mockResolvedValue('/patient-new.wav')
    const view=render(<WaveformPlayer media={{patientAudio:{assetId:'patient',url:'/patient.wav'},metadata,accompaniment:{assetId:'backing',url:'/backing.wav'}}} events={events} waveFactory={waveFactory} visualizerFactory={()=>visualizer} onRefreshMedia={refresh}/>)
    const first=view.container.querySelector('audio')!
    first.currentTime=12
    fireEvent.click(screen.getByRole('tab',{name:'人声'}))
    fireEvent.click(screen.getByRole('button',{name:'播放'}));await screen.findByRole('button',{name:'暂停'})
    play.mockClear();fireEvent.error(first)
    await waitFor(()=>expect(view.container.querySelector('audio')).not.toBe(first))
    const renewed=view.container.querySelector('audio')!
    fireEvent.loadedMetadata(renewed)
    await waitFor(()=>expect(visualizer.start).toHaveBeenCalledTimes(2))
    expect(renewed.currentTime).toBe(12)
    expect(play).toHaveBeenCalled()
    expect(screen.getByRole('tab',{name:'人声'})).toHaveAttribute('aria-selected','true')
    expect(screen.getByRole('button',{name:'暂停'})).toBeInTheDocument()
  })

})

it('历史录音直接切换伴奏且人声始终只有患者音频', async () => {
  const view = render(<WaveformPlayer media={{patientAudio:{assetId:'patient',url:'/patient.wav'},accompaniment:{assetId:'backing',url:'/backing.wav'},manualAccompaniment:true,accompanimentOffsetMillis:2000}} events={[]} waveFactory={()=>({addRegion:vi.fn(),destroy:vi.fn()})} visualizerFactory={()=>({start:vi.fn(),stop:vi.fn(),destroy:vi.fn()})} />)
  const [patient,backing] = view.container.querySelectorAll('audio')
  for(const node of [patient,backing]) Object.defineProperty(node,'play',{value:vi.fn().mockResolvedValue(undefined)})
  expect(screen.getByRole('tab',{name:'人声'})).toHaveAttribute('aria-selected','true')
  expect(screen.queryByRole('spinbutton',{name:'伴奏偏移（秒）'})).not.toBeInTheDocument()
  expect(screen.queryByText(/此录音缺少/)).not.toBeInTheDocument()
  fireEvent.click(screen.getByRole('tab',{name:'人声 + 伴奏'}))
  patient.currentTime = 10
  fireEvent.click(screen.getByRole('button',{name:'播放'}))
  await waitFor(()=>expect(backing.currentTime).toBe(10))
  fireEvent.click(screen.getByRole('tab',{name:'人声'}))
  expect(backing.paused).toBe(true)
  expect(patient.currentTime).toBe(10)
  expect(patient).toHaveAttribute('src','/patient.wav')
})
