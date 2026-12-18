import { useEffect, useMemo, useState } from 'react'
import { hasPitchChanges, renderTunedBacking, supportsTunedBacking } from '../TunedBacking'
import type { PlaybackMetadata } from '../types'

type Outcome = {
  request: object
  result: { url: string; timeline: PlaybackMetadata } | null
}

export function useTunedBacking(
  input: string, asset: string | undefined, metadata: PlaybackMetadata | null | undefined, offset = 0, manual = false,
) {
  const shifted = useMemo(() => hasPitchChanges(metadata), [metadata])
  const eligible = shifted && !manual && supportsTunedBacking() && Boolean(input && asset && asset === metadata?.accompaniment_asset_id)
  const request = useMemo(() => ({ input, asset, metadata, offset, eligible }), [input, asset, metadata, offset, eligible])
  const [outcome, setOutcome] = useState<Outcome | null>(null)
  useEffect(() => {
    const { input, asset, metadata, offset, eligible } = request
    if (!eligible || !metadata || !asset) return
    const controller = new AbortController()
    let url: string | undefined
    void renderTunedBacking(input, asset, metadata, offset, controller.signal).then(rendered => {
      if (controller.signal.aborted) return
      url = URL.createObjectURL(rendered.blob)
      setOutcome({ request, result: { url, timeline: rendered.timeline } })
    }).catch(() => {
      if (!controller.signal.aborted) setOutcome({ request, result: null })
    })
    return () => {
      controller.abort()
      if (url) URL.revokeObjectURL(url)
    }
  }, [request])
  if (!shifted) return { url: input, timeline: metadata, offset, status: 'original' as const }
  const current = outcome?.request === request ? outcome : undefined
  if (current?.result) return { ...current.result, offset: 0, status: 'ready' as const }
  return { url: '', timeline: null, offset: 0, retryable: eligible, status: eligible && !current ? 'loading' as const : 'failed' as const }
}
