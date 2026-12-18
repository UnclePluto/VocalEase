import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { http, HttpResponse } from 'msw'
import { expect, it, vi } from 'vitest'
import { ConfigProvider } from 'antd'

import { useAuthStore } from '../../auth/store'
import { server } from '../../test/server'
import { uploadWithGrant } from '../songs/api'
import { AppReleasePage } from './AppReleasePage'

vi.mock('../songs/api', () => ({ uploadWithGrant: vi.fn(), confirmUpload: vi.fn().mockResolvedValue({}) }))
const envelope = (data: unknown) => ({ code: 'ok', message: '', request_id: 'release-test', data })
const release = {
  id: '00000000-0000-0000-0000-000000000007', application_id: 'com.vocaease.patient', channel: 'stable',
  version_code: 7, version_name: '1.1.1', notes: '更新试用', min_sdk: 29,
  status: 'draft', asset: 'asset', asset_status: 'ready', size: 1024, sha256: '', published_at: null, created_at: '2026-11-13',
}

function showPage(role: 'system_admin' | 'doctor' = 'system_admin') {
  useAuthStore.setState({ accessToken: 'local-token', status: 'authenticated', user: { login_id: 'local-admin', role, must_change_password: false } })
  return render(<ConfigProvider theme={{ token: { motion: false } }}><QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}><AppReleasePage /></QueryClientProvider></ConfigProvider>)
}

it('管理员发布版本后列表刷新为可撤回状态', async () => {
  let published = false
  server.use(
    http.get('/api/v1/admin/app-releases/', () => HttpResponse.json(envelope({ results: [{ ...release, status: published ? 'published' : 'draft' }] }))),
    http.post('/api/v1/admin/app-releases/:id/publish/', () => { published = true; return HttpResponse.json(envelope({ ...release, status: 'published' })) }),
  )
  showPage()
  await userEvent.click(await screen.findByRole('button', { name: '发布' }))
  const dialog = await screen.findByRole('dialog')
  await userEvent.click(within(dialog).getByRole('button', { name: /确.*定/ }))
  expect(await screen.findByRole('button', { name: '撤回' })).toBeEnabled()
  expect(published).toBe(true)
})

it('医生不能读取或发布客户端版本', () => {
  let requests = 0
  server.use(http.get('/api/v1/admin/app-releases/', () => { requests++; return HttpResponse.json(envelope({ results: [] })) }))
  showPage('doctor')
  expect(screen.getByText('仅系统管理员可以管理客户端版本')).toBeVisible()
  expect(screen.queryByRole('button', { name: '新增版本' })).not.toBeInTheDocument()
  expect(requests).toBe(0)
})

it('上传失败后复用已有版本草稿重试，上传成功后可再发布', async () => {
  let creates = 0
  let grants = 0
  server.use(
    http.get('/api/v1/admin/app-releases/', () => HttpResponse.json(envelope({ results: [] }))),
    http.post('/api/v1/admin/app-releases/', () => { creates++; return HttpResponse.json(envelope(release), { status: 201 }) }),
    http.post('/api/v1/admin/app-releases/:id/upload-grant/', () => {
      grants++
      return HttpResponse.json(envelope({ asset_id: 'asset', upload_url: '/api/v1/media/local-upload/asset/', upload_token: '', fields: {}, expires_at: '2099-01-01' }), { status: 201 })
    }),
  )
  vi.mocked(uploadWithGrant).mockRejectedValueOnce(new Error('本机模拟网络断开')).mockResolvedValueOnce(undefined)
  showPage()
  await userEvent.click(screen.getByRole('button', { name: '新增版本' }))
  await userEvent.type(screen.getByLabelText('展示版本号'), '1.1.1')
  await userEvent.type(screen.getByLabelText('内部版本号 versionCode'), '7')
  await userEvent.type(screen.getByLabelText('更新说明'), '更新试用')
  fireEvent.change(screen.getByLabelText('APK 安装包'), { target: { files: [new File(['APK fixture'], 'update.apk')] } })
  await userEvent.click(screen.getByRole('button', { name: '上传并保存草稿' }))
  expect(await screen.findByText('本机模拟网络断开')).toBeVisible()
  await userEvent.click(screen.getByRole('button', { name: '上传并保存草稿' }))
  await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument())
  expect(creates).toBe(1)
  expect(grants).toBe(2)
})
