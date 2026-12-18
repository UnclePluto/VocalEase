import {expect,it,vi} from 'vitest'
import {PatientAudioAnalyser} from './PatientAudioAnalyser'
function fixture(silent=false, sampleRate=48000, tones=[220]){
 const samples = new Float32Array(4096)
 if (!silent) for (let i = 0; i < samples.length; i++) {
   for (const tone of tones) samples[i] += .3 * Math.sin(2 * Math.PI * tone * i / sampleRate)
 }
 const analyser={fftSize:4096,frequencyBinCount:2048,connect:vi.fn(),disconnect:vi.fn(),getFloatTimeDomainData:(out:Float32Array)=>out.set(samples),getByteFrequencyData:(out:Uint8Array)=>out.fill(silent?0:100),getFloatFrequencyData:(out:Float32Array)=>{out.fill(-Infinity);if(!silent)out[19]=-12}}
 const context={state:'running',sampleRate,destination:{},createMediaElementSource:vi.fn(()=>({connect:vi.fn(),disconnect:vi.fn()})),createAnalyser:()=>analyser,resume:vi.fn().mockResolvedValue(undefined),close:vi.fn()}
 return {context:context as unknown as AudioContext,createSource:context.createMediaElementSource}
}
it('reusesPatientSourceAcrossPauseAndReattachment',async()=>{
 const {context,createSource}=fixture(),media=document.createElement('audio');document.body.append(media)
 const first=new PatientAudioAnalyser(()=>context);await first.attach(media);await first.resume();expect(first.sample().pitchHz).toBeCloseTo(220,0)
 first.close();const next=new PatientAudioAnalyser(()=>context);await next.attach(media);expect(createSource).toHaveBeenCalledTimes(1);next.close();media.remove()
})
it('silenceIsNotCorsErrorAndNoFallbackInventsSamples',async()=>{
 const {context}=fixture(true),media=document.createElement('audio'),patient=new PatientAudioAnalyser(()=>context)
 await patient.attach(media);expect(patient.sample()).toMatchObject({status:'silent',pitchHz:null,rmsDbfs:null})
 Object.defineProperty(media,'error',{value:{code:4}});expect(patient.sample().status).toBe('unavailable');patient.close()
})

it('FFT保留原始dB值采样率和录音时间，不把字节强度冒充声压',async()=>{
 const {context}=fixture(),media=document.createElement('audio');media.currentTime=3.25
 const patient=new PatientAudioAnalyser(()=>context);await patient.attach(media)
 const frame=patient.sample()
 expect(frame.spectrumDbfs?.[19]).toBe(-12)
 expect(frame.spectrumDbfs?.[0]).toBe(-Infinity)
 expect(frame).toMatchObject({sampleRate:48000,fftSize:4096,mediaTimeSeconds:3.25})
 patient.close()
})

it.each([[48000, 7780], [44100, 8600]])('采样率 %i Hz 下高频 %i Hz 不会混叠为 220 Hz', async (rate, alias) => {
  for (const tones of [[alias], [alias, 330]]) {
    const { context } = fixture(false, rate, tones)
    const patient = new PatientAudioAnalyser(() => context)
    await patient.attach(document.createElement('audio'))
    const frame = patient.sample()
    expect(frame.status).toBe('ready')
    expect(frame.rmsDbfs).toBeGreaterThan(-20)
    expect(frame.timeDomain[1]).toBeCloseTo(tones.reduce((sum, hz) => sum + .3 * Math.sin(2 * Math.PI * hz / rate), 0))
    if (tones.length === 1) expect(frame.pitchHz).toBeNull()
    else expect(frame.pitchHz).toBeCloseTo(330, 0)
    patient.close()
  }
})
