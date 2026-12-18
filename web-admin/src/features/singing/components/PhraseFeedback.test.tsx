import { fireEvent, render, screen } from '@testing-library/react'
import { expect, it, vi } from 'vitest'
import { PhraseFeedback } from './PhraseFeedback'

const feedback = {
  version: 1, source: 'recorded_audio', duration_ms: 5200,
  phrases: [{ start_ms: 1700, end_ms: 3800, voiced_ms: 1200, within_50_cents_percent: 92, median_cents: -16 }],
}

it('使用录音时刻定位并显示逐句偏差', () => {
  const seek = vi.fn()
  render(<PhraseFeedback feedback={feedback} seconds={2} onSeek={seek} />)
  expect(screen.getByRole('button')).toHaveAttribute('aria-current', 'true')
  expect(screen.getByText('偏差中位数 -16 音分')).toBeInTheDocument()
  fireEvent.click(screen.getByText('92%'))
  expect(seek).toHaveBeenCalledWith(1.7)
})

it('无可比录音、未知版本、越界时间不展示', () => {
  for (const extra of [{ source: 'mock' }, { duration_ms: 1700 }, { version: 2 }, { phrases: [] }]) {
    render(<PhraseFeedback feedback={{ ...feedback, ...extra }} seconds={2} onSeek={vi.fn()} />)
  }
  expect(screen.queryByText('逐句回听')).not.toBeInTheDocument()
})
