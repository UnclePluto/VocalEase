import type { PatientAudioFrame } from './PatientAudioAnalyser'

export const SPECTRUM_MIN_DB = -110
export const SPECTRUM_WINDOW_SECONDS = 12
const BAND_COUNT = 360
export type SpectrumSlice = { seconds:number; levels:Float32Array; maxHz:number }

/** 同一组对数频带用于上方曲线和下方瀑布；每带取实际 FFT 的最大值，保留窄带峰。 */
export function spectrumSlice(frame:PatientAudioFrame,seconds:number):SpectrumSlice|null {
  const data=frame.spectrumDbfs,rate=frame.sampleRate,fft=frame.fftSize
  if(frame.status==='unavailable'||!data?.length||!rate||!fft||!Number.isFinite(rate)||rate<=100||fft!==data.length*2||!Number.isFinite(seconds))return null
  const maxHz=Math.min(8000,rate/2),levels=new Float32Array(BAND_COUNT).fill(SPECTRUM_MIN_DB)
  const binHz=rate/fft
  for(let band=0;band<BAND_COUNT;band++){
    const from=50*(maxHz/50)**(band/BAND_COUNT),to=50*(maxHz/50)**((band+1)/BAND_COUNT)
    const first=Math.min(data.length-1,Math.max(0,Math.ceil(from/binHz)))
    const last=Math.min(data.length-1,Math.floor(to/binHz))
    if(last<first){
      const value=data[Math.min(data.length-1,Math.round(Math.sqrt(from*to)/binHz))]
      if(Number.isFinite(value))levels[band]=Math.max(SPECTRUM_MIN_DB,Math.min(0,value))
      continue
    }
    for(let bin=first;bin<=last;bin++)if(Number.isFinite(data[bin]))levels[band]=Math.max(levels[band],Math.min(0,data[bin]))
  }
  return {seconds,levels,maxHz}
}

/** 以录音时钟采样，最多保存最近十二秒；暂停不填充假历史，跳转后重新积累。 */
export class SpectrumHistory {
  rows:SpectrumSlice[]=[]
  peaks=new Float32Array(BAND_COUNT).fill(SPECTRUM_MIN_DB)
  latest:SpectrumSlice|null=null
  update(slice:SpectrumSlice):boolean {
    const prior=this.latest
    if(prior&&(slice.seconds<prior.seconds-.01||slice.seconds-prior.seconds>.5||slice.maxHz!==prior.maxHz))this.reset()
    if(this.latest&&slice.seconds-this.latest.seconds<.045)return false
    this.latest=slice
    this.rows=this.rows.filter(row=>row.seconds>slice.seconds-SPECTRUM_WINDOW_SECONDS)
    this.rows.push(slice)
    for(let i=0;i<BAND_COUNT;i++)this.peaks[i]=Math.max(this.peaks[i],slice.levels[i])
    return true
  }
  reset(){this.rows=[];this.latest=null;this.peaks.fill(SPECTRUM_MIN_DB)}
}

const colorStops=[[0,9,17,33],[.2,28,38,78],[.45,91,46,126],[.7,199,71,137],[.88,246,156,91],[1,255,238,162]]
export function spectrumColor(db:number):[number,number,number] {
  const value=Math.max(0,Math.min(1,(db-SPECTRUM_MIN_DB)/-SPECTRUM_MIN_DB))
  const right=colorStops.findIndex(stop=>stop[0]>=value)
  if(right<=0)return [9,17,33]
  const a=colorStops[right-1],b=colorStops[right],weight=(value-a[0])/(b[0]-a[0])
  return [1,2,3].map(i=>Math.round(a[i]+(b[i]-a[i])*weight)) as [number,number,number]
}
const palette=Array.from({length:256},(_,i)=>spectrumColor(SPECTRUM_MIN_DB+i/255*-SPECTRUM_MIN_DB))
const margins={left:48,right:16,top:20,bottom:30}

export class VoiceSpectrumRenderer {
  readonly history=new SpectrumHistory()
  private imageCanvas=document.createElement('canvas')
  private dead=false
  constructor(private spectrum:HTMLCanvasElement,private waterfall:HTMLCanvasElement){
    this.imageCanvas.width=BAND_COUNT;this.imageCanvas.height=240
    this.paint()
  }
  update(frame:PatientAudioFrame,seconds:number){
    if(this.dead)return
    const slice=spectrumSlice(frame,frame.mediaTimeSeconds??seconds)
    if(!slice){this.reset();return}
    if(this.history.update(slice))this.paint()
  }
  reset(){this.history.reset();if(!this.dead)this.paint()}
  resize(){if(!this.dead)this.paint()}
  destroy(){this.dead=true;this.history.reset()}
  private prepare(canvas:HTMLCanvasElement){
    const width=canvas.clientWidth||640,height=canvas.clientHeight||220,dpr=Math.min(window.devicePixelRatio||1,2)
    if(canvas.width!==Math.round(width*dpr)||canvas.height!==Math.round(height*dpr)){
      canvas.width=Math.round(width*dpr);canvas.height=Math.round(height*dpr)
    }
    const ctx=canvas.getContext('2d');if(!ctx)return null
    ctx.setTransform(dpr,0,0,dpr,0,0);ctx.fillStyle='#091121';ctx.fillRect(0,0,width,height)
    ctx.font='11px sans-serif'
    return {ctx,width,height,w:Math.max(1,width-margins.left-margins.right),h:Math.max(1,height-margins.top-margins.bottom)}
  }
  private frequencyAxis(ctx:CanvasRenderingContext2D,w:number,h:number,maxHz:number){
    for(const hz of [50,100,200,500,1000,2000,4000,8000]){
      if(hz>maxHz)continue
      const x=margins.left+Math.log(hz/50)/Math.log(maxHz/50)*w
      ctx.strokeStyle='#233047';ctx.beginPath();ctx.moveTo(x,margins.top);ctx.lineTo(x,margins.top+h);ctx.stroke()
      ctx.fillStyle='#91a3bb';ctx.textAlign='center';ctx.fillText(hz>=1000?`${hz/1000}k`:String(hz),x,margins.top+h+19)
    }
    ctx.textAlign='right';ctx.fillText('Hz',margins.left+w,margins.top-7)
  }
  private paint(){
    this.paintSpectrum();this.paintWaterfall()
  }
  private paintSpectrum(){
    const plot=this.prepare(this.spectrum);if(!plot)return
    const {ctx,w,h}=plot,maxHz=this.history.latest?.maxHz??8000
    this.frequencyAxis(ctx,w,h,maxHz)
    for(let db=-100;db<=0;db+=20){
      const y=margins.top+(-db/-SPECTRUM_MIN_DB)*h
      ctx.strokeStyle='#233047';ctx.beginPath();ctx.moveTo(margins.left,y);ctx.lineTo(margins.left+w,y);ctx.stroke()
      ctx.fillStyle='#91a3bb';ctx.textAlign='right';ctx.fillText(String(db),margins.left-8,y+4)
    }
    ctx.textAlign='left';ctx.fillText('dBFS',4,12)
    const curve=(levels:Float32Array,color:string)=>{
      ctx.strokeStyle=color;ctx.lineWidth=1.5;ctx.beginPath()
      for(let i=0;i<levels.length;i++){
        const x=margins.left+(i+.5)/levels.length*w,y=margins.top+(-levels[i]/-SPECTRUM_MIN_DB)*h
        if(i)ctx.lineTo(x,y);else ctx.moveTo(x,y)
      }
      ctx.stroke()
    }
    if(this.history.latest){curve(this.history.peaks,'#e66982');curve(this.history.latest.levels,'#f8dc74')}
  }
  private paintWaterfall(){
    const plot=this.prepare(this.waterfall);if(!plot)return
    const {ctx,w,h}=plot,latest=this.history.latest,off=this.imageCanvas.getContext('2d')
    if(latest&&off){
      const image=off.createImageData(BAND_COUNT,240),start=latest.seconds-SPECTRUM_WINDOW_SECONDS
      for(let y=0;y<240;y++){
        const seconds=start+(y+.5)/240*SPECTRUM_WINDOW_SECONDS
        let row:SpectrumSlice|undefined
        for(let i=this.history.rows.length-1;i>=0;i--)if(this.history.rows[i].seconds<=seconds+.025){row=this.history.rows[i];break}
        for(let band=0;band<BAND_COUNT;band++){
          const db=row?.levels[band]??SPECTRUM_MIN_DB,index=Math.round((db-SPECTRUM_MIN_DB)/-SPECTRUM_MIN_DB*255)
          const color=palette[Math.max(0,Math.min(255,index))],pixel=(y*BAND_COUNT+band)*4
          image.data[pixel]=color[0];image.data[pixel+1]=color[1];image.data[pixel+2]=color[2];image.data[pixel+3]=255
        }
      }
      off.putImageData(image,0,0);ctx.imageSmoothingEnabled=false
      ctx.drawImage(this.imageCanvas,margins.left,margins.top,w,h)
    }
    this.frequencyAxis(ctx,w,h,latest?.maxHz??8000)
    ctx.fillStyle='#91a3bb';ctx.textAlign='left';ctx.fillText('录音秒',2,12)
    for(const ago of [12,9,6,3,0]){
      const seconds=(latest?.seconds??0)-ago;if(seconds<0)continue
      const y=margins.top+(1-ago/12)*h
      ctx.fillStyle='#91a3bb';ctx.textAlign='right';ctx.fillText(seconds.toFixed(1),margins.left-8,y+4)
    }
  }
}
