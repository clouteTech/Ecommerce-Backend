import { useState } from 'react'
import { Link, useNavigate } from 'react-router-dom'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { api, toApiError } from '../../services/apiClient'
import { Alert, Badge, Button, Card, SelectField, Spinner, TextField } from '../../components/ui'
import { Modal, useToast } from '../../components/feedback'
import { DataTable, Pagination } from '../../components/Table'
import { useAppSelector } from '../../store'
import { homeFor } from '../../utils/roles'

export interface Notice { id: string; channel: 'EMAIL' | 'IN_APP'; title: string; body: string; status: string; createdAt: string; templateCode: string; audience: string; readAt?: string | null; emailTo?: string | null; error?: string | null; link?: string | null }
export interface Template { id: string; code: string; channel: string; subject: string; body: string; status: 'ACTIVE' | 'INACTIVE'; updatedAt: string }
interface Paged<T> { items: T[]; page: number; size: number; total: number; totalPages: number }
const d = <T,>(p: Promise<{ data: T }>) => p.then((r) => r.data)

export const notificationApi = {
  inbox: (unread: boolean, page: number) => d(api.get<Paged<Notice>>('/api/notifications', { params: { unread, page, size: 12 } })),
  unread: () => d(api.get<{ unread: number }>('/api/notifications/unread-count')),
  read: (id: string) => api.post(`/api/notifications/${id}/read`),
  readAll: () => d(api.post<{ marked: number }>('/api/notifications/read-all')),
  templates: () => d(api.get<Template[]>('/api/admin/notifications/templates')),
  updateTemplate: (id: string, b: { subject: string; body: string; status: string }) => d(api.put<Template>(`/api/admin/notifications/templates/${id}`, b)),
  history: (params: { channel: string; status: string; page: number }) => d(api.get<Paged<Notice>>('/api/admin/notifications/history', { params: { channel: params.channel || undefined, status: params.status || undefined, page: params.page, size: 15 } })),
  stats: () => d(api.get<{ emailsSent: number; emailsFailed: number; inAppUnread: number; inAppRead: number }>('/api/admin/notifications/stats')),
}

/** Bell with the unread count, polled every 30 s. Shown in the storefront header. */
export function NotificationBell() {
  const user = useAppSelector((s) => s.auth.user)
  const q = useQuery({ queryKey: ['unread'], queryFn: notificationApi.unread, enabled: !!user, refetchInterval: 30_000 })
  if (!user) return null
  const n = q.data?.unread ?? 0
  return <Link to="/notifications" aria-label={`Notifications, ${n} unread`} className="relative font-medium text-slate-700 hover:text-indigo-600">Alerts{n > 0 && <span className="ml-1 rounded-full bg-red-600 px-1.5 py-0.5 text-xs font-bold text-white">{n > 99 ? '99+' : n}</span>}</Link>
}

export function NotificationsPage() {
  const qc = useQueryClient(); const toast = useToast(); const nav = useNavigate(); const user = useAppSelector((s) => s.auth.user)!
  const [unread, setUnread] = useState(false); const [page, setPage] = useState(0)
  const list = useQuery({ queryKey: ['inbox', unread, page], queryFn: () => notificationApi.inbox(unread, page), placeholderData: (p) => p, refetchInterval: 30_000 })
  const refresh = () => { qc.invalidateQueries({ queryKey: ['inbox'] }); qc.invalidateQueries({ queryKey: ['unread'] }) }
  const read = useMutation({ mutationFn: notificationApi.read, onSuccess: refresh })
  const all = useMutation({ mutationFn: notificationApi.readAll, onSuccess: (r) => { refresh(); toast('success', `${r.marked} marked as read`) } })
  const open = (n: Notice) => { if (!n.readAt) read.mutate(n.id); if (n.link) nav(n.link) }
  return (
    <div className="mx-auto max-w-3xl space-y-4 p-1">
      <div className="flex flex-wrap items-center justify-between gap-2"><div><h1 className="text-2xl font-bold text-slate-900">Notifications</h1><p className="text-sm text-slate-500">Updates about your orders, returns, payments and account.</p></div>
        <div className="flex gap-2"><Button variant="secondary" onClick={() => { setUnread(!unread); setPage(0) }}>{unread ? 'Show all' : 'Unread only'}</Button><Button variant="secondary" loading={all.isPending} onClick={() => all.mutate()}>Mark all as read</Button></div></div>
      {user.userType === 'CUSTOMER' && <p className="text-sm text-slate-600">Choose which emails you get in <Link to="/customer/profile" className="text-indigo-600 hover:underline">your profile preferences</Link>.</p>}
      {list.isLoading ? <Spinner /> : list.error ? <Alert>{toApiError(list.error).message}</Alert> : list.data?.items.length === 0 ? <Card><p className="text-slate-600">{unread ? 'No unread notifications.' : 'You have no notifications yet.'}</p></Card> : (
        <ul className="space-y-2">{list.data?.items.map((n) => (
          <li key={n.id}><button onClick={() => open(n)} className={`w-full rounded-xl border p-4 text-left transition hover:border-indigo-400 ${n.readAt ? 'border-slate-200 bg-white' : 'border-indigo-200 bg-indigo-50'}`}>
            <div className="flex items-start justify-between gap-2"><div><div className={`text-sm ${n.readAt ? 'font-medium' : 'font-bold'} text-slate-900`}>{n.title}</div><div className="mt-1 text-sm text-slate-600">{n.body}</div></div>{!n.readAt && <Badge tone="indigo">New</Badge>}</div>
            <div className="mt-2 text-xs text-slate-400">{new Date(n.createdAt).toLocaleString()}{n.audience === 'ADMINS' ? ' · team alert' : ''}</div></button></li>))}</ul>)}
      {list.data && <Pagination page={page} size={12} total={list.data.total} onPage={setPage} />}
      <p className="text-xs text-slate-400"><Link to={homeFor(user.userType)} className="hover:underline">Back to dashboard</Link></p>
    </div>
  )
}

function TemplateModal({ t, onClose }: { t: Template; onClose: () => void }) {
  const qc = useQueryClient(); const toast = useToast(); const [subject, setSubject] = useState(t.subject); const [body, setBody] = useState(t.body); const [status, setStatus] = useState(t.status)
  const m = useMutation({ mutationFn: () => notificationApi.updateTemplate(t.id, { subject, body, status }), onSuccess: () => { qc.invalidateQueries({ queryKey: ['templates'] }); toast('success', 'Template saved'); onClose() } })
  return (
    <Modal title={`${t.code} (${t.channel === 'EMAIL' ? 'email' : 'in-app'})`} onClose={onClose} wide>
      <form className="space-y-3" onSubmit={(e) => { e.preventDefault(); m.mutate() }}>
        {m.error && <Alert>{toApiError(m.error).message}</Alert>}
        <TextField label="Subject / title" value={subject} onChange={(e) => setSubject(e.target.value)} maxLength={150} />
        <div><label htmlFor="tpl-body" className="mb-1 block text-sm font-medium text-slate-700">Message</label><textarea id="tpl-body" rows={5} value={body} onChange={(e) => setBody(e.target.value)} maxLength={2000} className="w-full rounded-lg border border-slate-300 px-3 py-2 text-sm" /></div>
        <p className="text-xs text-slate-500">Placeholders: {'{{orderNumber}} {{totalFormatted}} {{amountFormatted}} {{statusLabel}} {{reason}} {{title}} {{sku}} {{available}} {{tracking}} {{returnStatus}}'}</p>
        <SelectField label="Status" value={status} onChange={(e) => setStatus(e.target.value as 'ACTIVE' | 'INACTIVE')}><option>ACTIVE</option><option>INACTIVE</option></SelectField>
        <div className="flex justify-end gap-2"><Button variant="secondary" type="button" onClick={onClose}>Cancel</Button><Button type="submit" loading={m.isPending} disabled={subject.trim().length < 3 || body.trim().length < 3}>Save template</Button></div>
      </form>
    </Modal>
  )
}

export function NotificationAdminPage() {
  const [tab, setTab] = useState<'history' | 'templates'>('history'); const [channel, setChannel] = useState(''); const [status, setStatus] = useState(''); const [page, setPage] = useState(0); const [edit, setEdit] = useState<Template | null>(null)
  const stats = useQuery({ queryKey: ['notif-stats'], queryFn: notificationApi.stats })
  const hist = useQuery({ queryKey: ['notif-history', channel, status, page], queryFn: () => notificationApi.history({ channel, status, page }), placeholderData: (p) => p, enabled: tab === 'history' })
  const tpl = useQuery({ queryKey: ['templates'], queryFn: notificationApi.templates, enabled: tab === 'templates', retry: false })
  return (
    <div className="space-y-4"><div><h1 className="text-2xl font-bold text-slate-900">Notification centre</h1><p className="text-sm text-slate-500">Delivery history and message templates.</p></div>
      <div className="grid gap-3 sm:grid-cols-4">{[['emailsSent', 'Emails sent'], ['emailsFailed', 'Emails failed'], ['inAppUnread', 'In-app unread'], ['inAppRead', 'In-app read']].map(([k, l]) => <Card key={k}><p className="text-3xl font-bold">{stats.data ? (stats.data as Record<string, number>)[k] : '-'}</p><p className="text-xs text-slate-500">{l}</p></Card>)}</div>
      <div role="tablist" className="flex gap-2 border-b border-slate-200">{([['history', 'History'], ['templates', 'Templates']] as const).map(([k, l]) => <button key={k} role="tab" aria-selected={tab === k} onClick={() => setTab(k)} className={`-mb-px border-b-2 px-3 py-2 text-sm font-medium ${tab === k ? 'border-indigo-600 text-indigo-600' : 'border-transparent text-slate-500'}`}>{l}</button>)}</div>
      {tab === 'history' && <Card><div className="mb-3 grid gap-3 sm:grid-cols-2"><SelectField label="Channel" value={channel} onChange={(e) => { setChannel(e.target.value); setPage(0) }}><option value="">All</option><option value="EMAIL">Email</option><option value="IN_APP">In-app</option></SelectField>
        <SelectField label="Status" value={status} onChange={(e) => { setStatus(e.target.value); setPage(0) }}><option value="">All</option>{['SENT', 'FAILED', 'UNREAD', 'READ'].map((s) => <option key={s}>{s}</option>)}</SelectField></div>
        {hist.error && <Alert>{toApiError(hist.error).message}</Alert>}
        <DataTable loading={hist.isLoading} rows={hist.data?.items} rowKey={(n) => n.id} empty="Nothing sent yet." columns={[{ header: 'When', cell: (n) => new Date(n.createdAt).toLocaleString() }, { header: 'Channel', cell: (n) => n.channel }, { header: 'Template', cell: (n) => <span className="font-mono text-xs">{n.templateCode}</span> }, { header: 'To', cell: (n) => n.emailTo ?? (n.audience === 'ADMINS' ? 'Admin team' : 'In-app') }, { header: 'Title', cell: (n) => n.title }, { header: 'Status', cell: (n) => <Badge tone={n.status === 'FAILED' ? 'red' : n.status === 'SENT' || n.status === 'READ' ? 'green' : 'amber'}>{n.status}</Badge> }]} />
        {hist.data && <Pagination page={page} size={15} total={hist.data.total} onPage={setPage} />}</Card>}
      {tab === 'templates' && <Card>{tpl.error && <Alert>{toApiError(tpl.error).message}</Alert>}<DataTable loading={tpl.isLoading} rows={tpl.data} rowKey={(t) => t.id} empty="No templates." columns={[{ header: 'Code', cell: (t) => <span className="font-mono text-xs">{t.code}</span> }, { header: 'Channel', cell: (t) => t.channel }, { header: 'Subject', cell: (t) => t.subject }, { header: 'Status', cell: (t) => <Badge tone={t.status === 'ACTIVE' ? 'green' : 'slate'}>{t.status}</Badge> },
        { header: '', cell: (t) => <Button variant="secondary" aria-label={`Edit template ${t.code} ${t.channel}`} onClick={() => setEdit(t)}>Edit</Button> }]} /></Card>}
      {edit && <TemplateModal t={edit} onClose={() => setEdit(null)} />}</div>
  )
}
