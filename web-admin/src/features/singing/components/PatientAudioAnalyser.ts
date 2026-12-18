export type PatientAudioFrame = {timeDomain:Float32Array;frequency:Uint8Array;rmsDbfs:number|null;pitchHz:number|null;status:'ready'|'silent'|'unavailable';spectrumDbfs?:Float32Array;sampleRate?:number;fftSize?:number;mediaTimeSeconds?:number}
export interface PatientSampler {attach(media:HTMLMediaElement):Promise<void>;sample():PatientAudioFrame;resume():Promise<void>;close():void}
type SharedSource={context:AudioContext;source:MediaElementAudioSourceNode;analyser:AnalyserNode;owners:number}
const sources=new WeakMap<HTMLMediaElement,SharedSource>()
const empty=():PatientAudioFrame=>({timeDomain:new Float32Array(0),frequency:new Uint8Array(0),rmsDbfs:null,pitchHz:null,status:'unavailable'})

// 与安卓使用相同的加窗 sinc 低通，只用于 YIN 抽取。波形、RMS 和频谱仍来自原始全带宽信号。
const filters = new Map<number, Float64Array>()
function lowPass(step: number) {
  const existing = filters.get(step)
  if (existing) return existing
  const radius = 5 * step
  const cutoff = .34 / step
  const taps = new Float64Array(radius * 2 + 1)
  let sum = 0
  for (let i = 0; i < taps.length; i++) {
    const n = i - radius
    const sinc = n === 0 ? 2 * cutoff : Math.sin(2 * Math.PI * cutoff * n) / (Math.PI * n)
    taps[i] = sinc * (.54 + .46 * Math.cos(Math.PI * n / radius))
    sum += taps[i]
  }
  for (let i = 0; i < taps.length; i++) taps[i] /= sum
  filters.set(step, taps)
  return taps
}

function analysisWindow(samples: Float32Array, sampleRate: number, step: number) {
  const size = Math.min(samples.length, Math.round(sampleRate * .046))
  const start = samples.length - size
  if (step === 1) return samples.subarray(start)
  const taps = lowPass(step)
  if (size < taps.length) return new Float32Array(0)
  const length = Math.floor((size - taps.length) / step) + 1
  const pad = Math.floor((size - taps.length - (length - 1) * step) / 2)
  const data = new Float32Array(length)
  const half = Math.floor(taps.length / 2)
  for (let i = 0; i < length; i++) {
    const left = start + pad + i * step
    let value = samples[left + half] * taps[half]
    for (let j = 0; j < half; j++) {
      value += (samples[left + j] + samples[left + taps.length - 1 - j]) * taps[j]
    }
    data[i] = value
  }
  return data
}

/** YIN：低能量或非周期信号不提供音高，两个图始终取同一个患者节点。 */
function pitch(samples:Float32Array,sampleRate:number):number|null {
  const step=Math.max(1,Math.floor(sampleRate/8000)),rate=sampleRate/step
  const data = analysisWindow(samples, sampleRate, step)
  const length = data.length
  let energy = 0
  for (const value of data) energy += value * value
  if (!length || !Number.isFinite(energy) || energy < length * .008 ** 2) return null
  const min=Math.floor(rate/1000),max=Math.min(Math.ceil(rate/65),Math.floor(length/2)),difference=new Float32Array(max+1)
  let cumulative=0
  for(let lag=1;lag<=max;lag++){
    let sum=0;for(let i=0;i<length-max;i++){const delta=data[i]-data[i+lag];sum+=delta*delta}
    difference[lag]=sum;cumulative+=sum
    difference[lag]=cumulative>0?sum*lag/cumulative:1
  }
  for(let lag=min;lag<max;lag++){
    if(difference[lag]>=.15)continue
    while(lag+1<max&&difference[lag+1]<difference[lag])lag++
    const left=difference[lag-1],center=difference[lag],right=difference[lag+1],denominator=2*(2*center-left-right)
    const offset=denominator?(right-left)/denominator:0
    const hz = rate / (lag + Math.max(-1, Math.min(1, offset)))
    return hz >= 65 && hz <= 1000 ? hz : null
  }
  return null
}
export class PatientAudioAnalyser implements PatientSampler {
  private shared:SharedSource|null=null
  private media:HTMLMediaElement|null=null
  constructor(private createContext:()=>AudioContext=()=>new AudioContext()){}
  async attach(media:HTMLMediaElement){
    if(this.media===media)return
    this.close()
    let shared=sources.get(media)
    if(!shared){
      const context=this.createContext(),source=context.createMediaElementSource(media),analyser=context.createAnalyser()
      analyser.fftSize=4096;analyser.smoothingTimeConstant=.3
      shared={context,source,analyser,owners:0};sources.set(media,shared)
    }
    if(shared.context.state==='closed')throw new Error('患者声音采样已释放，请重新准备回放')
    if(shared.owners++===0){shared.source.connect(shared.analyser);shared.analyser.connect(shared.context.destination)}
    this.media=media;this.shared=shared
    await this.resume()
  }
  async resume(){await this.shared?.context.resume()}
  sample():PatientAudioFrame{
    const shared=this.shared
    if(!shared||this.media?.error||shared.context.state==='closed')return empty()
    const timeDomain=new Float32Array(shared.analyser.fftSize),frequency=new Uint8Array(shared.analyser.frequencyBinCount)
    const spectrumDbfs=new Float32Array(shared.analyser.frequencyBinCount)
    try{shared.analyser.getFloatTimeDomainData(timeDomain);shared.analyser.getByteFrequencyData(frequency);shared.analyser.getFloatFrequencyData(spectrumDbfs)}catch{return empty()}
    let sum=0;for(const value of timeDomain)sum+=value*value
    const rms=Math.sqrt(sum/timeDomain.length),silent=rms<.008
    return {timeDomain,frequency,spectrumDbfs,sampleRate:shared.context.sampleRate,fftSize:shared.analyser.fftSize,mediaTimeSeconds:this.media?.currentTime,
      rmsDbfs:rms>0?20*Math.log10(rms):null,pitchHz:silent?null:pitch(timeDomain,shared.context.sampleRate),status:silent?'silent':'ready'}
  }
  close(){
    const shared=this.shared,media=this.media
    this.shared=null;this.media=null
    if(!shared||!media)return
    if(--shared.owners===0){
      shared.source.disconnect();shared.analyser.disconnect()
      // StrictMode/effect 重新挂载期间复用已绑定节点；只有 DOM 移除且无人使用才关闭。
      queueMicrotask(()=>{if(!media.isConnected&&shared.owners===0&&shared.context.state!=='closed')void shared.context.close()})
    }
  }
}
