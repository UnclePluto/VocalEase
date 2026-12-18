import { apiRequest } from '../../api/client'
import { ApiError } from '../../api/errors'
import type { UploadGrant } from '../songs/types'

export type AppRelease = {
  id: string
  application_id: 'com.vocaease.patient' | 'com.vocaease.patient.sample'
  channel: 'stable' | 'preview'
  version_code: number
  version_name: string
  notes: string
  min_sdk: number
  status: 'draft' | 'published' | 'withdrawn'
  asset: string | null
  asset_status: string | null
  size: number | null
  sha256: string
  published_at: string | null
  created_at: string
}

export type ReleaseWrite = Pick<AppRelease, 'application_id' | 'channel' | 'version_code' | 'version_name' | 'notes' | 'min_sdk'>

export function listReleases(signal?: AbortSignal) {
  return apiRequest<{ results: AppRelease[] }>('/v1/admin/app-releases/', { signal })
}

export async function createRelease(values: ReleaseWrite) {
  try {
    return await apiRequest<AppRelease>('/v1/admin/app-releases/', { method: 'POST', body: JSON.stringify(values) })
  } catch (failure) {
    if (!(failure instanceof ApiError) || failure.status !== 409) throw failure
    const { results } = await listReleases()
    const existing = results.find(release => release.application_id === values.application_id && release.channel === values.channel
      && release.version_code === values.version_code && release.version_name === values.version_name.trim()
      && release.notes === values.notes.trim() && release.min_sdk === values.min_sdk && release.status === 'draft')
    if (!existing) throw failure
    return existing
  }
}

export function requestPackageUpload(id: string, size: number) {
  return apiRequest<UploadGrant>(`/v1/admin/app-releases/${id}/upload-grant/`, { method: 'POST', body: JSON.stringify({ size }) })
}

export function setReleasePublished(id: string, publish: boolean) {
  return apiRequest<AppRelease>(`/v1/admin/app-releases/${id}/${publish ? 'publish' : 'withdraw'}/`, { method: 'POST' })
}
