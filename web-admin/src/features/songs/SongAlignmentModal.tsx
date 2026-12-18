import { useMutation, useQuery } from '@tanstack/react-query'
import { Alert, Button, Checkbox, Input, InputNumber, Modal, Space, Spin, Tag } from 'antd'
import { useRef, useState } from 'react'

import { ApiError } from '../../api/errors'
import { getSong, requestPreview, verifyTrackAlignment, type TrackAlignmentRequest } from './api'
import type { Song } from './types'

const sections = ['前段', '中段', '尾段']
const tracks = ['原唱', '伴奏']
type Pair = [number | null, number | null]

export function SongAlignmentModal({ song, onClose, onSaved }: { song: Song; onClose(): void; onSaved(): void }) {
  const detail = useQuery({
    queryKey: ['songs', 'alignment', song.id], gcTime: 0, retry: false, refetchOnWindowFocus: false,
    queryFn: async ({ signal }) => {
      const current = await getSong(song.id, signal)
      if (!current.source_asset || !current.accompaniment_asset || !current.alignment_source_fingerprint ||
          !current.alignment_accompaniment_fingerprint) return { current, urls: null }
      const [source, backing] = await Promise.all([
        requestPreview(song.id, signal, 'source'), requestPreview(song.id, signal, 'accompaniment'),
      ])
      return { current, urls: [source.url, backing.url] }
    },
  })
  const save = useMutation({
    mutationFn: (body: TrackAlignmentRequest) => verifyTrackAlignment(song.id, body),
    onSuccess: onSaved, retry: false,
  })
  const current = detail.data?.current
  const urls = detail.data?.urls
  const close = () => { if (!save.isPending) onClose() }
  return <Modal open title={`伴奏校准 · ${song.title}`} width={660} onCancel={close} footer={null} destroyOnHidden>
    {detail.isPending && <Spin aria-label="正在准备双轨" />}
    {detail.isError && <Alert type="error" title="无法准备试听，请核对歌曲资源" action={<Button onClick={() => void detail.refetch()}>重试</Button>} />}
    {current && !urls && <Alert type="warning" title="请先补齐原唱和伴奏资源" />}
    {current && urls && <AlignmentEditor
      key={current.alignment_source_fingerprint + ':' + current.alignment_accompaniment_fingerprint}
      song={current} urls={urls} busy={save.isPending} onSave={save.mutate} onReload={() => void detail.refetch()} />}
    {save.error && <Alert type="error" title={save.error instanceof ApiError ? save.error.message : '保存失败，请重新检查两轨资源'}
      action={<Button onClick={() => { save.reset(); void detail.refetch() }}>刷新资源</Button>} />}
  </Modal>
}

function AlignmentEditor({ song, urls, busy, onSave, onReload }: {
  song: Song; urls: string[]; busy: boolean; onSave(body: TrackAlignmentRequest): void; onReload(): void
}) {
  const media = useRef<(HTMLAudioElement | null)[]>([])
  const [markers, setMarkers] = useState<Pair[]>([[null, null], [null, null], [null, null]])
  const [evidence, setEvidence] = useState('')
  const [checked, setChecked] = useState(false)
  const [failed, setFailed] = useState(false)
  const offsets = markers.map(([a, b]) => a === null || b === null ? null : b - a)
  const complete = offsets.every(v => v !== null)
  const ordered = markers.every(([a, b], i) => i === 0 || (a! > markers[i - 1][0]! && b! > markers[i - 1][1]!))
  const error = !complete ? null : !ordered ? '请按前、中、尾的时间顺序标记三个不同位置'
    : Math.min(...offsets) < 0 ? '伴奏开头有缺失，请补齐静音后重新核验'
    : Math.max(...offsets) - Math.min(...offsets) > 60 ? '三处偏移相差超过 60 毫秒，请复核标记或处理音轨漂移' : null
  const median = complete ? [...offsets].sort((a, b) => a - b)[1] : null
  const update = (i: number, j: number, ms: number | null) => {
    setChecked(false)
    setMarkers(previous => previous.map((pair, index) => {
      if (i !== index) return pair
      const copy: Pair = [...pair]
      copy[j] = ms
      return copy
    }))
  }
  const submit = () => {
    if (!complete || error || median === null || !checked || busy || failed) return
    const [source, backing] = markers[offsets.indexOf(median)]
    onSave({
      source_marker_ms: source!, accompaniment_marker_ms: backing!,
      expected_source_fingerprint: song.alignment_source_fingerprint!,
      expected_accompaniment_fingerprint: song.alignment_accompaniment_fingerprint!,
      evidence: evidence.trim() + ' ｜ 三处原唱/伴奏时间（毫秒） ' + markers.map(pair => pair.join('/')).join('、'),
    })
  }
  return <Space direction="vertical" size={14} style={{ width: '100%' }}>
    <div>{song.alignment_verified ? <Tag color="success">已核验 +{song.accompaniment_offset_ms} ms</Tag> : <Tag>尚未核验</Tag>}
      两轨分别找同一声鼓点或明显节拍，暂停后取点。可直接输入毫秒值。</div>
    <div className="alignment-audio">{urls.map((url, j) => <label key={j}>{tracks[j]}
      <audio aria-label={tracks[j] + '核验试听'} controls preload="metadata" ref={el => { media.current[j] = el }}
        src={url} onPlay={() => media.current[1 - j]?.pause()} onError={() => setFailed(true)} />
    </label>)}</div>
    {failed && <Alert type="warning" title="试听加载失败" action={<Button onClick={() => { setFailed(false); onReload() }}>刷新试听</Button>} />}
    {sections.map((name, i) => <div key={name} className="alignment-markers">
      <strong>{name}</strong>
      {tracks.map((track, j) => <Space.Compact key={track}>
        <InputNumber aria-label={name + track + '毫秒'} min={0} max={song.duration_seconds * 1000} precision={0}
          placeholder={track} value={markers[i][j]} onChange={ms => update(i, j, ms)} />
        <Button aria-label={name + track + '取点'} onClick={() => {
          const player = media.current[j]
          if (player && player.readyState >= 1) {
            player.pause()
            update(i, j, Math.round(player.currentTime * 1000))
          }
        }}>取点</Button>
      </Space.Compact>)}
      <span>{offsets[i] === null ? '—' : offsets[i] + ' ms'}</span>
    </div>)}
    {error ? <Alert type="warning" title={error} /> : median !== null && <Alert type="success" title={`采用三处偏移的中位数 +${median} ms`} />}
    <Input.TextArea aria-label="核验依据" placeholder="记录核验依据，如所选节拍、音轨来源等，至少 5 个字" maxLength={800} value={evidence} onChange={e => setEvidence(e.target.value)} />
    <Checkbox checked={checked} onChange={e => setChecked(e.target.checked)}>已试听并核对三处节拍，确认用于后续演唱</Checkbox>
    <Button type="primary" disabled={!complete || !!error || failed || !checked || evidence.trim().length < 5} loading={busy} onClick={submit}>保存伴奏校准</Button>
  </Space>
}
