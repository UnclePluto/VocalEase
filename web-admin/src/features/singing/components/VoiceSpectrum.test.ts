import { expect,it } from 'vitest'
import type { PatientAudioFrame } from './PatientAudioAnalyser'
import { spectrumSlice,SpectrumHistory,SPECTRUM_MIN_DB,spectrumColor } from './VoiceSpectrum'

function frame(rate=48000,frequency=220):PatientAudioFrame {
  const data=new Float32Array(2048).fill(-Infinity)
  data[Math.round(frequency/(rate/4096))]=-18
  return {timeDomain:new Float32Array(0),frequency:new Uint8Array(0),spectrumDbfs:data,sampleRate:rate,fftSize:4096,rmsDbfs:-12,pitchHz:frequency,status:'ready'}
}
it('同一频率在不同采样率下仍落在正确Hz位置，且保留原始dBFS',()=>{
  for(const rate of [16000,44100,48000]){
    const slice=spectrumSlice(frame(rate,500),1)!
    const index=slice.levels.indexOf(-18)
    const hz=50*(slice.maxHz/50)**((index+.5)/slice.levels.length)
    expect(hz).toBeCloseTo(500,-2)
    expect(Math.abs(hz-500)).toBeLessThan(20)
  }
})
it('静音是暗色基线，不将不可用采样或非有限频率值画成声音',()=>{
  const silent=frame();silent.spectrumDbfs!.fill(-Infinity);silent.status='silent'
  expect(spectrumSlice(silent,0)!.levels.every(db=>db===SPECTRUM_MIN_DB)).toBe(true)
  expect(spectrumSlice({...silent,status:'unavailable'},0)).toBeNull()
  expect(spectrumSlice({...silent,spectrumDbfs:undefined},0)).toBeNull()
  expect(spectrumSlice({...silent,sampleRate:NaN},0)).toBeNull()
  silent.spectrumDbfs!.fill(NaN)
  expect(spectrumSlice(silent,0)!.levels.every(db=>db===SPECTRUM_MIN_DB)).toBe(true)
})
it('录音时钟未推进时不重复累积，历史窗口有明确上限',()=>{
  const history=new SpectrumHistory(),slice=spectrumSlice(frame(),0)!
  history.update(slice)
  expect(history.update(slice)).toBe(false)
  for(let i=1;i<=400;i++)history.update({...slice,seconds:i/20})
  expect(history.rows.length).toBeLessThanOrEqual(241)
  expect(history.rows[0].seconds).toBeGreaterThan(8)
  expect(history.latest?.seconds).toBe(20)
})
it('跳转前后不连成假历史，也不沿用上一段的峰值',()=>{
  const history=new SpectrumHistory(),slice=spectrumSlice(frame(),1)!
  history.update(slice)
  const silent={...slice,seconds:10,levels:new Float32Array(slice.levels.length).fill(SPECTRUM_MIN_DB)}
  history.update(silent)
  expect(history.rows).toHaveLength(1)
  expect(history.peaks.every(db=>db===SPECTRUM_MIN_DB)).toBe(true)
  history.update({...silent,seconds:2})
  expect(history.rows).toHaveLength(1)
  expect(history.latest?.seconds).toBe(2)
})
it('声音越强色阶越亮，电平超出显示范围时安全截断',()=>{
  const brightness=(db:number)=>spectrumColor(db).reduce((a,b)=>a+b,0)
  expect(brightness(-20)).toBeGreaterThan(brightness(-80))
  expect(spectrumColor(-Infinity)).toEqual(spectrumColor(-110))
  expect(spectrumColor(10)).toEqual(spectrumColor(0))
})
