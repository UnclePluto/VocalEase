import type { PlaybackAnchor, PlaybackMetadata } from './types'

const RATE = 32_000
const MAX_SECONDS = 12 * 60
const MAX_BYTES = 50 * 1024 * 1024
const MAX_CUTS = 512
type Clip = { start: number; end: number; source: number; ratio: number }

export function hasPitchChanges(metadata?: PlaybackMetadata | null): boolean {
  return Boolean(metadata?.anchors.some(a => (a.pitch_semitones ?? 0) !== 0))
}

export function supportsTunedBacking(): boolean {
  return typeof OfflineAudioContext !== 'undefined' &&
    typeof HTMLMediaElement !== 'undefined' && 'preservesPitch' in HTMLMediaElement.prototype &&
    typeof URL.createObjectURL === 'function'
}

// 先以 p = 2^(半音/12) 重采样得到目标调性，再由媒体元素以 speed / p 保调播放。
// 只构造跟随播放器的私有时间轴。原始录像、患者音频和服务端锚点都保持不变。
export function planTunedBacking(metadata: PlaybackMetadata, assetId: string, offsetMs: number) {
  if (metadata.schema_version !== 2 || ![44100, 48000].includes(metadata.sample_rate) || !assetId || assetId !== metadata.accompaniment_asset_id ||
      !Number.isSafeInteger(offsetMs) || metadata.anchors.length < 2 || metadata.anchors.length > 10000) {
    throw new Error('伴奏绑定或时间轴无效')
  }
  const clips: Clip[] = []
  const anchors: PlaybackAnchor[] = []
  let cursor = 0
  for (const [index, anchor] of metadata.anchors.entries()) {
    const next = metadata.anchors[index + 1]
    const shift = anchor.pitch_semitones ?? 0
    const speed = anchor.speed ?? 1
    if (!Number.isInteger(shift) || Math.abs(shift) > 6 || !Number.isFinite(speed) || speed < .5 || speed > 2 ||
        typeof anchor.playing !== 'boolean' || !['source', 'accompaniment'].includes(anchor.track) ||
        !Number.isSafeInteger(anchor.segment) || anchor.segment < 0 ||
        !Number.isSafeInteger(anchor.song_ms) || anchor.song_ms < 0 ||
        !Number.isSafeInteger(anchor.recording_ms) || anchor.recording_ms < 0 ||
        (next && (next.recording_ms <= anchor.recording_ms || next.segment < anchor.segment ||
          (next.segment === anchor.segment && next.song_ms < anchor.song_ms)))) throw new Error('演唱调节参数无效')
    const ratio = 2 ** (shift / 12)
    const rate = speed / ratio
    anchors.push({ ...anchor, song_ms: cursor * 1000, speed: rate, pitch_semitones: 0 })
    if (!anchor.playing || !next) continue
    const source = (anchor.song_ms + offsetMs) / 1000
    const end = cursor + (next.recording_ms - anchor.recording_ms) / 1000 * rate
    if (end > MAX_SECONDS || source > MAX_SECONDS) throw new Error('伴奏过长')
    const last = clips.at(-1)
    // 同调连续区间不切碎，避免每次周期校时都触发一次淡出与重启。
    if (last && last.ratio === ratio && Math.abs(last.source + (cursor - last.start) * ratio - source) <= .05) {
      last.end = end
    } else {
      clips.push({ start: cursor, end, source, ratio })
    }
    cursor = end
  }
  if (!cursor || clips.length > MAX_CUTS) throw new Error('伴奏有效区间不支持本地处理')
  return { clips, duration: cursor, timeline: { ...metadata, anchors } }
}

async function wav(buffer: AudioBuffer, signal: AbortSignal): Promise<Blob> {
  const channels = Array.from({ length: buffer.numberOfChannels }, (_, i) => buffer.getChannelData(i))
  const bytes = buffer.length * channels.length * 2
  const header = new DataView(new ArrayBuffer(44))
  function tag(at: number, value: string) {
    for (let i = 0; i < value.length; i++) header.setUint8(at + i, value.charCodeAt(i))
  }
  tag(0, 'RIFF')
  header.setUint32(4, 36 + bytes, true)
  tag(8, 'WAVEfmt ')
  header.setUint32(16, 16, true)
  header.setUint16(20, 1, true)
  header.setUint16(22, channels.length, true)
  header.setUint32(24, buffer.sampleRate, true)
  header.setUint32(28, buffer.sampleRate * channels.length * 2, true)
  header.setUint16(32, channels.length * 2, true)
  header.setUint16(34, 16, true)
  tag(36, 'data')
  header.setUint32(40, bytes, true)
  // 分片生成本地 WAV，分批让出主线程，切换患者时放弃剩余工作。
  const parts: Blob[] = [new Blob([header])]
  let deadline = performance.now() + 8
  for (let start = 0; start < buffer.length; start += 65536) {
    signal.throwIfAborted()
    const frames = Math.min(65536, buffer.length - start)
    const chunk = new DataView(new ArrayBuffer(frames * channels.length * 2))
    let offset = 0
    for (let i = start; i < start + frames; i++) {
      for (const channel of channels) {
        chunk.setInt16(offset, Math.max(-32768, Math.min(32767, Math.round(channel[i] * 32767))), true)
        offset += 2
      }
    }
    parts.push(new Blob([chunk]))
    if (performance.now() >= deadline) {
      await new Promise(resolve => setTimeout(resolve, 0))
      deadline = performance.now() + 8
    }
  }
  return new Blob(parts, { type: 'audio/wav' })
}

export async function renderTunedBacking(
  url: string, assetId: string, metadata: PlaybackMetadata, offsetMs: number, signal: AbortSignal,
) {
  const { clips, duration, timeline } = planTunedBacking(metadata, assetId, offsetMs)
  signal.throwIfAborted()
  const response = await fetch(url, { signal, cache: 'no-store', referrerPolicy: 'no-referrer' })
  if (!response.ok || Number(response.headers.get('content-length')) > MAX_BYTES) throw new Error('伴奏下载失败')
  const bytes = await response.arrayBuffer()
  if (!bytes.byteLength || bytes.byteLength > MAX_BYTES) throw new Error('伴奏大小不支持')
  signal.throwIfAborted()
  const decoder = new OfflineAudioContext(1, 1, RATE)
  const buffer = await decoder.decodeAudioData(bytes)
  signal.throwIfAborted()
  if (buffer.duration > MAX_SECONDS || buffer.numberOfChannels > 2) throw new Error('伴奏格式超出本地处理范围')
  const context = new OfflineAudioContext(buffer.numberOfChannels, Math.ceil(duration * RATE), RATE)
  let audible = false
  for (const clip of clips) {
    // 当伴奏偏移为负时保留前导静音。超出源文件的部分保持静音，不回绕。
    const source = Math.max(0, clip.source)
    const start = clip.start + (source - clip.source) / clip.ratio
    const end = Math.min(clip.end, start + (buffer.duration - source) / clip.ratio)
    if (end <= start) continue
    audible = true
    const node = context.createBufferSource()
    node.buffer = buffer
    node.playbackRate.value = clip.ratio
    const gain = context.createGain()
    const fade = Math.min(.004, (end - start) / 3)
    gain.gain.setValueAtTime(0, start)
    gain.gain.linearRampToValueAtTime(1, start + fade)
    gain.gain.setValueAtTime(1, end - fade)
    gain.gain.linearRampToValueAtTime(0, end)
    node.connect(gain).connect(context.destination)
    node.start(start, source)
    node.stop(end)
  }
  if (!audible) throw new Error('伴奏与录制没有重合区间')
  const rendered = await context.startRendering()
  signal.throwIfAborted()
  return { blob: await wav(rendered, signal), timeline }
}
