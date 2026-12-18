import { useEffect, useRef } from 'react'
import type { PatientAudioFrame } from './PatientAudioAnalyser'
import { VoiceSpectrumRenderer } from './VoiceSpectrum'

export function VoiceSpectrumPanel({frame,seconds,playing,resetKey=0}:{frame:PatientAudioFrame|null;seconds:number;playing:boolean;resetKey?:number}){
  const spectrum=useRef<HTMLCanvasElement>(null),waterfall=useRef<HTMLCanvasElement>(null)
  const renderer=useRef<VoiceSpectrumRenderer|null>(null)
  useEffect(()=>{
    if(!spectrum.current||!waterfall.current)return
    const created=new VoiceSpectrumRenderer(spectrum.current,waterfall.current)
    renderer.current=created
    const resize=new ResizeObserver(()=>created.resize())
    resize.observe(spectrum.current)
    return()=>{resize.disconnect();created.destroy();renderer.current=null}
  },[])
  useEffect(()=>{renderer.current?.reset()},[resetKey])
  useEffect(()=>{if(frame&&playing)renderer.current?.update(frame,seconds)},[frame,seconds,playing])
  const unavailable=frame?.status==='unavailable'||(frame!==null&&!frame.spectrumDbfs)
  return <div className="voice-board-plots voice-spectral-plots" aria-label="患者录音频谱分析">
    <div>
      <div className="voice-plot-title"><h3>频谱图</h3><span>频率 Hz · 对数刻度</span></div>
      <div className="spectrum-legend"><span className="spectrum-current">黄色 · 当前频谱</span><span className="spectrum-peak">红色 · 峰值保持</span></div>
      <canvas ref={spectrum} className="patient-spectrum" aria-label="患者录音频谱图" role="img"/>
    </div>
    <div>
      <div className="voice-plot-title"><h3>声谱瀑布图</h3><span>最近 12 秒 · 新声音在下方</span></div>
      <canvas ref={waterfall} className="patient-spectrogram" aria-label="患者录音声谱瀑布图" role="img"/>
      <div className="spectrogram-scale" aria-label="声谱颜色表示数字录音相对电平，从负110到0 dBFS"><span>−110</span><i/><span>0 dBFS</span></div>
      <p className="spectrum-caption">{unavailable?'当前录音频谱采样不可用':!frame?'播放录音后显示频谱与声谱':playing?'采自患者录音，暂停可冻结查看，跳转后重新积累':'已暂停，保留当前频谱与声谱'}。dBFS 为数字录音相对电平。</p>
    </div>
  </div>
}
