import type { MusicFeedback } from '../types'

function timestamp(ms: number) {
  return [Math.floor(ms / 60000), Math.floor(ms / 1000) % 60].map(n => String(n).padStart(2, '0')).join(':')
}

export function PhraseFeedback({ feedback, seconds, onSeek }: {
  feedback?: MusicFeedback | null; seconds: number; onSeek(seconds: number): void
}) {
  if (feedback?.version !== 1 || feedback.source !== 'recorded_audio' || !Number.isSafeInteger(feedback.duration_ms)
      || !Array.isArray(feedback.phrases) || feedback.phrases.length === 0) return null
  const valid = feedback.phrases.every(p => p && [p.start_ms, p.end_ms, p.voiced_ms, p.within_50_cents_percent, p.median_cents].every(Number.isSafeInteger)
    && p.start_ms >= 0 && p.end_ms <= feedback.duration_ms && p.voiced_ms > 0 && p.voiced_ms <= p.end_ms - p.start_ms
    && p.within_50_cents_percent >= 0 && p.within_50_cents_percent <= 100)
  if (!valid) return null
  return <section className="phrase-feedback" aria-label="录音逐句回听">
    <h3>逐句回听</h3>
    <p>根据本次录音与参考旋律比较。百分比为可比较的有声片段中，音高偏差在 ±50 音分内的占比。点选片段回听。</p>
    <div>{feedback.phrases.map((phrase, index) => {
      const active = seconds * 1000 >= phrase.start_ms && seconds * 1000 < phrase.end_ms
      return <button type="button" key={phrase.start_ms} aria-current={active ? 'true' : undefined}
        onClick={() => onSeek(phrase.start_ms / 1000)}>
        <span>片段 {index + 1} · {timestamp(phrase.start_ms)}</span>
        <strong>{phrase.within_50_cents_percent}%</strong>
        <span>偏差中位数 {phrase.median_cents > 0 ? '+' : ''}{phrase.median_cents} 音分</span>
        <span>可比较 {(phrase.voiced_ms / 1000).toFixed(1)} 秒</span>
      </button>
    })}</div>
  </section>
}
