import { useQuery, useQueryClient } from '@tanstack/react-query'
import { Alert, Button, Form, Input, InputNumber, Modal, Progress, Select, Space, Table, Tag, message } from 'antd'
import { useEffect, useRef, useState } from 'react'

import { useAuthStore } from '../../auth/store'
import { confirmUpload, uploadWithGrant } from '../songs/api'
import { createRelease, listReleases, requestPackageUpload, setReleasePublished } from './api'
import type { AppRelease, ReleaseWrite } from './api'

const apkMime = 'application/vnd.android.package-archive'
const releaseKey = ['app-releases']
const statusLabels = { draft: '待发布', published: '已发布', withdrawn: '已撤回' }
const applicationOptions = [
  { value: 'com.vocaease.patient', label: '患者端' },
  { value: 'com.vocaease.patient.sample', label: '独立试唱包' },
]
const channelOptions = [{ value: 'stable', label: '正式渠道' }, { value: 'preview', label: '试用渠道' }]

function ReleaseUpload({ existing, onClose, onSaved }: { existing: AppRelease | null; onClose: () => void; onSaved: () => void }) {
  const [form] = Form.useForm<ReleaseWrite>()
  const [draft, setDraft] = useState<AppRelease | null>(existing)
  const [file, setFile] = useState<File | null>(null)
  const [busy, setBusy] = useState(false)
  const [progress, setProgress] = useState(0)
  const [error, setError] = useState('')
  const controller = useRef<AbortController | null>(null)
  useEffect(() => () => controller.current?.abort(), [])

  const submit = async () => {
    if (busy) return
    const values = await form.validateFields().catch(() => null)
    if (!values) return
    if (!file) { setError('请选择 APK 安装包'); return }
    if (!file.name.toLowerCase().endsWith('.apk') || file.size <= 0 || file.size > 256 * 1024 * 1024) {
      setError('请选择不超过 256MB 的 APK 安装包')
      return
    }
    setBusy(true)
    setError('')
    controller.current = new AbortController()
    try {
      const release = draft ?? await createRelease(values)
      setDraft(release)
      const grant = await requestPackageUpload(release.id, file.size)
      const packageFile = new File([file], file.name, { type: apkMime })
      await uploadWithGrant(grant, packageFile, { signal: controller.current.signal, onProgress: setProgress })
      if (grant.upload_url.startsWith('/api/')) await confirmUpload(grant.asset_id, controller.current.signal)
      onSaved()
    } catch (failure) {
      setError(failure instanceof Error ? failure.message : '安装包上传失败，请重试')
    } finally { setBusy(false) }
  }

  return <Modal open title={existing ? '继续上传安装包' : '新增客户端版本'} onCancel={onClose}
    closable={!busy} mask={{ closable: !busy }} keyboard={!busy} cancelButtonProps={{ disabled: busy }}
    cancelText="取消" okText={busy ? '正在上传' : '上传并保存草稿'} confirmLoading={busy} onOk={() => void submit()}>
    {error ? <Alert type="error" showIcon title={error} style={{ marginBottom: 16 }} /> : null}
    <Form form={form} layout="vertical" disabled={busy || draft !== null}
      initialValues={existing ?? { application_id: 'com.vocaease.patient', channel: 'stable', min_sdk: 29 }}>
      <Form.Item name="application_id" label="应用" rules={[{ required: true }]}><Select options={applicationOptions} /></Form.Item>
      <Form.Item name="channel" label="发布渠道" rules={[{ required: true }]}><Select options={channelOptions} /></Form.Item>
      <Form.Item name="version_name" label="展示版本号" rules={[{ required: true, max: 64 }]}><Input placeholder="例如 1.1.0" /></Form.Item>
      <Form.Item name="version_code" label="内部版本号 versionCode" rules={[{ required: true }]}><InputNumber min={1} max={2100000000} precision={0} style={{ width: '100%' }} /></Form.Item>
      <Form.Item name="min_sdk" label="最低 Android API" rules={[{ required: true }]}><InputNumber min={29} max={100} precision={0} /></Form.Item>
      <Form.Item name="notes" label="更新说明" rules={[{ required: true, whitespace: true, max: 4000 }]}><Input.TextArea rows={4} maxLength={4000} showCount /></Form.Item>
    </Form>
    <label htmlFor="release-apk">APK 安装包</label>
    <input id="release-apk" type="file" accept=".apk,application/vnd.android.package-archive" disabled={busy}
      onChange={event => { setFile(event.target.files?.[0] ?? null); setProgress(0) }} style={{ display: 'block', marginTop: 8, maxWidth: '100%' }} />
    {busy ? <Progress percent={progress} /> : null}
    <p style={{ color: '#667085', fontSize: 12 }}>填写安装包对应的包名和内部版本号，上传后可在列表中发布。</p>
  </Modal>
}

export function AppReleasePage() {
  const admin = useAuthStore(state => state.user?.role === 'system_admin')
  const query = useQuery({ queryKey: releaseKey, queryFn: ({ signal }) => listReleases(signal), enabled: admin, retry: false })
  const client = useQueryClient()
  const [upload, setUpload] = useState<{ existing: AppRelease | null } | null>(null)
  const [action, setAction] = useState<AppRelease | null>(null)
  const [actionBusy, setActionBusy] = useState(false)
  const [actionError, setActionError] = useState('')
  const [toast, contextHolder] = message.useMessage()

  if (!admin) return <Alert type="warning" title="仅系统管理员可以管理客户端版本" />

  const publish = async () => {
    if (!action || actionBusy) return
    setActionBusy(true)
    setActionError('')
    try {
      await setReleasePublished(action.id, action.status !== 'published')
      setAction(null)
      await client.invalidateQueries({ queryKey: releaseKey })
      void toast.success('版本状态已更新')
    } catch (failure) { setActionError(failure instanceof Error ? failure.message : '操作失败，请重试') }
    finally { setActionBusy(false) }
  }

  return <section className="management-page" aria-labelledby="app-release-title">
    {contextHolder}
    <div className="app-release-heading"><div><h1 id="app-release-title">客户端版本</h1><p>管理安卓安装包与更新发布</p></div>
      <Button type="primary" onClick={() => setUpload({ existing: null })}>新增版本</Button></div>
    {query.error ? <Alert type="error" showIcon title={query.error.message} action={<Button onClick={() => void query.refetch()}>重试</Button>} /> : null}
    <Table<AppRelease> rowKey="id" loading={query.isPending} dataSource={query.data?.results} scroll={{ x: 1000 }}
      locale={{ emptyText: '暂无客户端版本' }} pagination={{ pageSize: 10 }} columns={[
        { title: '应用', dataIndex: 'application_id', render: value => value === 'com.vocaease.patient' ? '患者端' : '独立试唱包' },
        { title: '渠道', dataIndex: 'channel', render: value => value === 'stable' ? '正式' : '试用' },
        { title: '版本', render: (_, row) => `${row.version_name}（${row.version_code}）` },
        { title: '更新说明', dataIndex: 'notes', ellipsis: true },
        { title: '安装包', render: (_, row) => row.asset_status === 'ready' && row.size ? `${(row.size / 1024 / 1024).toFixed(1)} MB` : '待上传' },
        { title: '状态', dataIndex: 'status', render: (value: AppRelease['status']) => <Tag color={value === 'published' ? 'green' : 'default'}>{statusLabels[value]}</Tag> },
        { title: '操作', render: (_, row) => <Space>
          {row.status === 'draft' ? <Button type="link" onClick={() => setUpload({ existing: row })}>上传安装包</Button> : null}
          <Button type="link" danger={row.status === 'published'} disabled={row.asset_status !== 'ready'}
            onClick={() => { setAction(row); setActionError('') }}>{row.status === 'published' ? '撤回' : '发布'}</Button>
        </Space> },
      ]} />
    {upload ? <ReleaseUpload key={upload.existing?.id ?? 'new'} existing={upload.existing} onClose={() => setUpload(null)}
      onSaved={() => { setUpload(null); void client.invalidateQueries({ queryKey: releaseKey }); void toast.success('安装包已上传，可发布更新') }} /> : null}
    <Modal open={action !== null} title={action?.status === 'published' ? '撤回这个版本？' : '发布这个版本？'} confirmLoading={actionBusy} okText="确定" cancelText="取消"
      onCancel={() => { if (!actionBusy) setAction(null) }} onOk={() => void publish()} cancelButtonProps={{ disabled: actionBusy }}>
      {actionError ? <Alert type="error" title={actionError} /> : null}
      <p>{action?.version_name}（{action?.version_code}）</p>
      <p>{action?.status === 'published' ? '撤回后，客户端检查更新时将获取其他已发布版本。' : '符合包名、渠道和系统版本的客户端将可以获取此更新。'}</p>
    </Modal>
  </section>
}
