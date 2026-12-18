import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { fireEvent, render, screen, waitFor } from '@testing-library/react'
import { http, HttpResponse } from 'msw'
import { expect, it, vi } from 'vitest'

import { server } from '../../test/server'
import { SongAlignmentModal } from './SongAlignmentModal'
import type { Song } from './types'

const song: Song = {
  id: 'song-1', title: '测试曲目', artist: '歌手', genre: '流行', language: '中文', duration_seconds: 160,
  source_asset: 'source', accompaniment_asset: 'backing', alignment_source_fingerprint: 'a'.repeat(64),
  alignment_accompaniment_fingerprint: 'b'.repeat(64), analysis_status: 'succeeded', publication_status: 'draft', uploaded_at: '',
}

it('三处节拍漂移时阻止提交，校准后提交实测中位数和当前双轨指纹', async () => {
  const received = vi.fn()
  const saved = vi.fn()
  const root = '/api/v1/admin/songs/song-1/'
  const ok = (data: unknown) => HttpResponse.json({ code: 'ok', data, message: '', request_id: 'alignment' })
  server.use(
    http.get(root, () => ok(song)),
    http.post(root + 'preview/', () => ok({ url: '/private/fixture.mp3', expires_at: '2030-10-10T10:00:00Z' })),
    http.post(root + 'track-alignment/', async ({ request }) => {
      received(await request.json())
      return ok({ offset_ms: 110 })
    }),
  )
  render(<QueryClientProvider client={new QueryClient()}><SongAlignmentModal song={song} onSaved={saved} onClose={vi.fn()} /></QueryClientProvider>)
  await screen.findByLabelText('前段原唱毫秒')
  for (const [i, label] of ['前段', '中段', '尾段'].entries()) {
    fireEvent.change(screen.getByLabelText(label + '原唱毫秒'), { target: { value: String(i * 50000 + 5000) } })
    fireEvent.change(screen.getByLabelText(label + '伴奏毫秒'), { target: { value: String(i * 50000 + [5100, 5110, 5400][i]) } })
  }
  expect(screen.getByText(/三处偏移相差超过/)).toBeInTheDocument()
  expect(screen.getByRole('button', { name: '保存伴奏校准' })).toBeDisabled()
  fireEvent.change(screen.getByLabelText('尾段伴奏毫秒'), { target: { value: '105120' } })
  fireEvent.change(screen.getByLabelText('核验依据'), { target: { value: '按三处鼓点核验' } })
  fireEvent.click(screen.getByRole('checkbox'))
  fireEvent.click(screen.getByRole('button', { name: '保存伴奏校准' }))
  await waitFor(() => expect(saved).toHaveBeenCalledOnce())
  expect(received).toHaveBeenCalledWith(expect.objectContaining({
    source_marker_ms: 55000, accompaniment_marker_ms: 55110,
    expected_source_fingerprint: song.alignment_source_fingerprint,
    expected_accompaniment_fingerprint: song.alignment_accompaniment_fingerprint,
    evidence: expect.stringContaining('105000/105120'),
  }))
})
