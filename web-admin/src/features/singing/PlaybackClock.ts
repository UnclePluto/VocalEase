import { songTimeAt, recordedPlaybackSpeedAt } from './PlaybackTimeline'
import { hasPitchChanges } from './TunedBacking'
import type { PlaybackMetadata } from './types'
export interface PlaybackClock {
  play(): Promise<void>
  pause(): void
  seek(seconds: number): void
  setFollowers(video:HTMLMediaElement|null,accompaniment:HTMLMediaElement|null,metadata?:PlaybackMetadata|null,offsetMillis?:number,manualOffsetMillis?:number):void
  setMode(mode:'combined'|'patient'):void
  currentTime(): number
  subscribe(listener: (seconds: number) => void): () => void
  destroy(): void
}
const DRIFT_SECONDS=.1
export function createPlaybackClock(audio: HTMLMediaElement, video?: HTMLMediaElement|null, accompaniment?: HTMLMediaElement|null, metadata?: PlaybackMetadata|null, offsetMillis=0, manualOffsetMillis?:number): PlaybackClock {
  const listeners=new Set<(seconds:number)=>void>()
  let mode:'combined'|'patient'='patient', wanted=false, buffering=false, destroyed=false, raf=0
  let videoRunning=false,backingRunning=false,backingFailed=false,videoFailed=false
  let unrenderedPitch=hasPitchChanges(metadata)
  if(video) video.muted=true
  // pause() 可能在先前的 play() Promise 完成前到达。只接受当前播放请求的错误。
  let backingGeneration = 0, videoGeneration = 0
  const stopBacking = () => {
    backingGeneration++
    backingRunning = false
    accompaniment?.pause()
  }
  const stopFollowers = () => {
    videoGeneration++
    videoRunning = false
    video?.pause()
    stopBacking()
  }
  const align = (media: HTMLMediaElement, seconds: number, rate = audio.playbackRate) => {
    const rateChanged = Math.abs(media.playbackRate - rate) > .000001
    if (Math.abs(media.currentTime - seconds) > (rateChanged ? .02 : DRIFT_SECONDS)) media.currentTime = seconds
    if (rateChanged) media.playbackRate = rate
  }
  const sync = () => {
    if (destroyed) return
    const seconds = audio.currentTime || 0
    if (video) {
      align(video, seconds)
      if (wanted && !buffering && !videoRunning && !videoFailed) {
        videoRunning = true
        const generation = ++videoGeneration
        void video.play().catch(() => {
          if (generation !== videoGeneration) return
          videoFailed = true
          videoRunning = false
        })
      }
    }
    if (accompaniment && mode === 'combined' && !unrenderedPitch && !backingFailed) {
      const follower = accompaniment
      const song = metadata ? songTimeAt(seconds, metadata) : manualOffsetMillis !== undefined ?
        { seconds: seconds + manualOffsetMillis / 1000, playing: true } : null
      const backingSeconds = song ? song.seconds + offsetMillis / 1000 : -1
      if (backingSeconds >= 0) align(follower, backingSeconds, audio.playbackRate * recordedPlaybackSpeedAt(seconds, metadata))
      if (wanted && !buffering && song?.playing && backingSeconds >= 0) {
        if (!backingRunning) {
          backingRunning = true
          const generation = ++backingGeneration
          void follower.play().catch(() => {
            if (generation !== backingGeneration) return
            backingRunning = false
            backingFailed = true
            follower.dispatchEvent(new Event('error'))
          })
        }
      } else if (backingRunning) stopBacking()
    } else if (backingRunning) stopBacking()
    listeners.forEach(listener => listener(seconds))
  }
  const tick=()=>{raf=0;if(!wanted||destroyed)return;sync();raf=requestAnimationFrame(tick)}
  const startLoop=()=>{if(!raf&&!destroyed&&wanted)raf=requestAnimationFrame(tick)}
  const stopLoop=()=>{if(raf)cancelAnimationFrame(raf);raf=0}
  const onPause=()=>{wanted=false;stopLoop();stopFollowers();sync()}
  const onPlaying=()=>{wanted=true;buffering=false;sync();startLoop()}
  const onWaiting=()=>{buffering=true;stopFollowers()}
  const onVisibility=()=>{if(document.hidden){audio.pause();onPause()}else sync()}
  const handlers:Record<string,()=>void>={timeupdate:sync,seeked:sync,ratechange:sync,playing:onPlaying,waiting:onWaiting,stalled:onWaiting,pause:onPause,ended:onPause,error:onPause}
  Object.entries(handlers).forEach(([event,handler])=>audio.addEventListener(event,handler))
  document.addEventListener('visibilitychange',onVisibility)
  return {
    async play(){backingFailed=false;videoFailed=false;await audio.play();if(destroyed)return;wanted=true;buffering=false;sync();startLoop()},
    pause(){audio.pause();onPause()},
    seek(seconds){audio.currentTime=Math.max(0,seconds);sync()},
    setFollowers(nextVideo,nextBacking,nextMetadata,nextOffset=0,nextManualOffset){
      stopFollowers();video=nextVideo;accompaniment=nextBacking;metadata=nextMetadata;offsetMillis=nextOffset;manualOffsetMillis=nextManualOffset
      unrenderedPitch=hasPitchChanges(metadata)
      videoFailed=false;backingFailed=false
      if(video) video.muted=true
      sync()
    },
    setMode(next){mode=accompaniment&&(metadata||manualOffsetMillis!==undefined)?next:'patient';backingFailed=false;sync()},
    currentTime:()=>audio.currentTime||0,
    subscribe(listener){listeners.add(listener);return()=>listeners.delete(listener)},
    destroy(){destroyed=true;wanted=false;stopLoop();Object.entries(handlers).forEach(([event,handler])=>audio.removeEventListener(event,handler));document.removeEventListener('visibilitychange',onVisibility);audio.pause();stopFollowers();listeners.clear()},
  }
}
