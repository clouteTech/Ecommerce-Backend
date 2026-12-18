import { useState } from 'react'
import { Link, useLocation, useParams } from 'react-router-dom'
import { portalBase } from '../admin/SellersPage'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { api, toApiError } from '../../services/apiClient'
import { Alert, Badge, Button, Card, SelectField, Spinner, TextField } from '../../components/ui'
import { Modal, useToast } from '../../components/feedback'
import { DataTable, Pagination } from '../../components/Table'
import { useAppSelector } from '../../store'

const d = <T,>(p: Promise<{ data: T }>) => p.then((r) => r.data)
const when = (v?: string | null) => (v ? new Date(v).toLocaleString() : '-')
export interface Ticket { id: string; ticketNumber: string; userId: string; userType: string; categoryCode: string; subject: string; status: string; priority: string; orderNumber?: string | null; assignedTo?: string | null; createdAt: string; updatedAt: string; resolvedAt?: string | null }
interface Message { id: string; authorType: string; body: string; internal: boolean; createdAt: string }
interface View { ticket: Ticket; messages: Message[]; history: { field: string; fromValue?: string; toValue: string; actor: string; createdAt: string }[]; assignments: { assignedTo?: string; assignedBy: string; note?: string; createdAt: string }[] }
interface Paged<T> { items: T[]; page: number; size: number; total: number; totalPages: number }
interface Category { code: string; name: string; audience: string }
const TONE: Record<string, 'slate' | 'green' | 'red' | 'amber' | 'indigo'> = { OPEN: 'amber', IN_PROGRESS: 'indigo', WAITING_CUSTOMER: 'amber', RESOLVED: 'green', CLOSED: 'slate' }
const label = (s: string) => s.replace(/_/g, ' ').toLowerCase().replace(/^\w/, (c) => c.toUpperCase())
const StatusBadge = ({ s }: { s: string }) => <Badge tone={TONE[s] ?? 'slate'}>{s === 'WAITING_CUSTOMER' ? 'Waiting for you' : label(s)}</Badge>

type Scope = 'customer' | 'seller'

/** Requester view (customers and sellers share it): their own tickets, start a new one, follow a conversation. */
export function MySupportPage({ scope }: { scope: Scope }) {
  const qc = useQueryClient(); const toast = useToast(); const [status, setStatus] = useState(''); const [page, setPage] = useState(0); const [open, setOpen] = useState(false)
  const base = `/api/${scope}/support`
  const cats = useQuery({ queryKey: ['support-cats', scope], queryFn: () => d(api.get<Category[]>(`${base}/categories`)) })
  const list = useQuery({ queryKey: ['support', scope, status, page], queryFn: () => d(api.get<Paged<Ticket>>(`${base}/tickets`, { params: { status: status || undefined, page, size: 10 } })), placeholderData: (p) => p })
  const [f, setF] = useState({ category: '', subject: '', message: '', orderNumber: '' })
  const create = useMutation({ mutationFn: () => d(api.post<View>(`${base}/tickets`, { category: f.category, subject: f.subject.trim(), message: f.message.trim(), orderNumber: f.orderNumber.trim() || undefined })), onSuccess: (v) => { toast('success', `Ticket ${v.ticket.ticketNumber} created`); setOpen(false); setF({ category: '', subject: '', message: '', orderNumber: '' }); qc.invalidateQueries({ queryKey: ['support'] }) } })
  const ok = f.category && f.subject.trim().length >= 5 && f.message.trim().length >= 10
  return (
    <div className="space-y-4">
      <div className="flex flex-wrap items-center justify-between gap-3"><div><h1 className="text-2xl font-bold text-slate-900">Help and support</h1><p className="text-sm text-slate-500">Ask us about an order, a payment or your account. We reply here.</p></div><Button onClick={() => setOpen(true)}>New ticket</Button></div>
      <Card>
        <div className="mb-3 w-56"><SelectField label="Status" value={status} onChange={(e) => { setStatus(e.target.value); setPage(0) }}><option value="">All</option>{['OPEN', 'IN_PROGRESS', 'WAITING_CUSTOMER', 'RESOLVED', 'CLOSED'].map((s) => <option key={s} value={s}>{label(s)}</option>)}</SelectField></div>
        {list.error && <Alert>{toApiError(list.error).message}</Alert>}
        <DataTable loading={list.isLoading} rows={list.data?.items} rowKey={(r) => r.id} empty="You have no tickets."
          columns={[{ header: 'Ticket', cell: (r) => <Link className="font-medium text-indigo-600 hover:underline" to={`/${scope}/support/${r.id}`}>{r.ticketNumber}</Link> }, { header: 'Subject', cell: (r) => r.subject }, { header: 'Status', cell: (r) => <StatusBadge s={r.status} /> }, { header: 'Updated', cell: (r) => <span className="text-xs">{when(r.updatedAt)}</span> }]} />
        {list.data && <Pagination page={page} size={10} total={list.data.total} onPage={setPage} />}
      </Card>
      {open && <Modal title="New support ticket" onClose={() => setOpen(false)}><form className="space-y-3" onSubmit={(e) => { e.preventDefault(); create.mutate() }}>{create.error && <Alert>{toApiError(create.error).message}</Alert>}
        <SelectField label="What is it about?" value={f.category} onChange={(e) => setF({ ...f, category: e.target.value })}><option value="">Choose…</option>{cats.data?.map((c) => <option key={c.code} value={c.code}>{c.name}</option>)}</SelectField>
        {scope === 'customer' && <TextField label="Order number (optional)" value={f.orderNumber} onChange={(e) => setF({ ...f, orderNumber: e.target.value })} maxLength={30} />}
        <TextField label="Subject" value={f.subject} onChange={(e) => setF({ ...f, subject: e.target.value })} maxLength={150} />
        <label className="block text-sm font-medium text-slate-700">Message<textarea className="mt-1 w-full rounded-lg border border-slate-300 px-3 py-2 text-sm focus:border-indigo-500 focus:outline-none focus:ring-1 focus:ring-indigo-500" rows={5} maxLength={4000} value={f.message} onChange={(e) => setF({ ...f, message: e.target.value })} /></label>
        <div className="flex justify-end gap-2"><Button type="button" variant="secondary" onClick={() => setOpen(false)}>Cancel</Button><Button type="submit" loading={create.isPending} disabled={!ok}>Send</Button></div></form></Modal>}
    </div>
  )
}

function Thread({ v }: { v: View }) {
  return <ol className="space-y-3">{v.messages.map((m) => (
    <li key={m.id} className={`rounded-lg border p-3 text-sm ${m.internal ? 'border-amber-300 bg-amber-50' : m.authorType === 'ADMIN' ? 'border-indigo-200 bg-indigo-50' : 'border-slate-200 bg-white'}`}>
      <div className="mb-1 flex flex-wrap items-center gap-2 text-xs text-slate-500"><b className="text-slate-700">{m.authorType === 'ADMIN' ? 'Support team' : m.authorType === 'SYSTEM' ? 'System' : 'Requester'}</b>{m.internal && <Badge tone="amber">internal note</Badge>}<span>{when(m.createdAt)}</span></div>
      <p className="whitespace-pre-wrap">{m.body}</p></li>))}</ol>
}

export function MyTicketPage({ scope }: { scope: Scope }) {
  const { id } = useParams(); const qc = useQueryClient(); const toast = useToast(); const base = `/api/${scope}/support/tickets/${id}`; const [text, setText] = useState('')
  const q = useQuery({ queryKey: ['support-ticket', scope, id], queryFn: () => d(api.get<View>(base)) })
  const set = (v: View) => qc.setQueryData(['support-ticket', scope, id], v)
  const reply = useMutation({ mutationFn: () => d(api.post<View>(`${base}/messages`, { body: text.trim() })), onSuccess: (v) => { set(v); setText(''); qc.invalidateQueries({ queryKey: ['support'] }) }, onError: (e) => toast('error', toApiError(e).message) })
  const close = useMutation({ mutationFn: () => d(api.post<View>(`${base}/close`)), onSuccess: (v) => { set(v); toast('success', 'Ticket closed'); qc.invalidateQueries({ queryKey: ['support'] }) }, onError: (e) => toast('error', toApiError(e).message) })
  if (q.isLoading) return <Spinner />
  if (q.error || !q.data) return <Alert>{toApiError(q.error).message}</Alert>
  const t = q.data.ticket; const closed = t.status === 'CLOSED'
  return (
    <div className="space-y-4"><Link to={`/${scope}/support`} className="text-sm text-indigo-600 hover:underline">← All tickets</Link>
      <div className="flex flex-wrap items-center gap-3"><h1 className="text-xl font-bold text-slate-900">{t.subject}</h1><StatusBadge s={t.status} /></div>
      <p className="text-xs text-slate-500">{t.ticketNumber} · {label(t.categoryCode)}{t.orderNumber ? ` · order ${t.orderNumber}` : ''} · opened {when(t.createdAt)}</p>
      <Thread v={q.data} />
      {closed ? <Alert kind="info">This ticket is closed. Start a new ticket if you need more help.</Alert> : (
        <Card><label className="block text-sm font-medium text-slate-700">Your reply<textarea className="mt-1 w-full rounded-lg border border-slate-300 px-3 py-2 text-sm" rows={4} maxLength={4000} value={text} onChange={(e) => setText(e.target.value)} /></label>
          <div className="mt-3 flex justify-between"><Button variant="secondary" loading={close.isPending} onClick={() => close.mutate()}>Close ticket</Button><Button loading={reply.isPending} disabled={text.trim().length < 2} onClick={() => reply.mutate()}>Send reply</Button></div></Card>)}
    </div>
  )
}

// ---------------- staff ----------------
export function SupportAdminPage() {
  const base = portalBase(useLocation().pathname)
  const [status, setStatus] = useState('OPEN'); const [category, setCategory] = useState(''); const [assigned, setAssigned] = useState(''); const [q, setQ] = useState(''); const [page, setPage] = useState(0)
  const cats = useQuery({ queryKey: ['support-cats-admin'], queryFn: () => d(api.get<Category[]>('/api/admin/support/categories')) })
  const stats = useQuery({ queryKey: ['support-stats'], queryFn: () => d(api.get<{ byStatus: Record<string, number>; unassigned: number; urgent: number; avgFirstResolutionHours: number }>('/api/admin/support/stats')) })
  const list = useQuery({ queryKey: ['support-admin', status, category, assigned, q, page], queryFn: () => d(api.get<Paged<Ticket>>('/api/admin/support/tickets', { params: { status: status || undefined, category: category || undefined, assigned: assigned || undefined, q: q || undefined, page, size: 12 } })), placeholderData: (p) => p })
  const tile = (l: string, v?: number | string) => <Card key={l}><p className="text-2xl font-bold">{v ?? '-'}</p><p className="text-xs text-slate-500">{l}</p></Card>
  return (
    <div className="space-y-4"><div><h1 className="text-2xl font-bold text-slate-900">Support queue</h1><p className="text-sm text-slate-500">Urgent tickets first, then oldest first.</p></div>
      <div className="grid gap-3 sm:grid-cols-5">{[tile('Open', stats.data?.byStatus.open), tile('In progress', stats.data?.byStatus.in_progress), tile('Waiting for customer', stats.data?.byStatus.waiting_customer), tile('Unassigned', stats.data?.unassigned), tile('Urgent', stats.data?.urgent)]}</div>
      <Card>
        <div className="mb-3 grid gap-3 sm:grid-cols-4">
          <SelectField label="Status" value={status} onChange={(e) => { setStatus(e.target.value); setPage(0) }}><option value="">All</option>{['OPEN', 'IN_PROGRESS', 'WAITING_CUSTOMER', 'RESOLVED', 'CLOSED'].map((s) => <option key={s} value={s}>{label(s)}</option>)}</SelectField>
          <SelectField label="Category" value={category} onChange={(e) => { setCategory(e.target.value); setPage(0) }}><option value="">All</option>{cats.data?.map((c) => <option key={c.code} value={c.code}>{c.name}</option>)}</SelectField>
          <SelectField label="Assigned" value={assigned} onChange={(e) => { setAssigned(e.target.value); setPage(0) }}><option value="">Anyone</option><option value="me">To me</option><option value="none">Unassigned</option></SelectField>
          <TextField label="Search" value={q} onChange={(e) => { setQ(e.target.value); setPage(0) }} />
        </div>
        {list.error && <Alert>{toApiError(list.error).message}</Alert>}
        <DataTable loading={list.isLoading} rows={list.data?.items} rowKey={(r) => r.id} empty="No tickets match."
          columns={[{ header: 'Ticket', cell: (r) => <Link className="font-medium text-indigo-600 hover:underline" to={`${base}/support/${r.id}`}>{r.ticketNumber}</Link> }, { header: 'Subject', cell: (r) => r.subject }, { header: 'From', cell: (r) => <Badge>{r.userType.toLowerCase()}</Badge> },
            { header: 'Priority', cell: (r) => <Badge tone={r.priority === 'URGENT' ? 'red' : r.priority === 'HIGH' ? 'amber' : 'slate'}>{r.priority.toLowerCase()}</Badge> }, { header: 'Status', cell: (r) => <StatusBadge s={r.status} /> }, { header: 'Opened', cell: (r) => <span className="text-xs">{when(r.createdAt)}</span> }]} />
        {list.data && <Pagination page={page} size={12} total={list.data.total} onPage={setPage} />}
      </Card>
    </div>
  )
}

export function SupportAdminTicketPage() {
  const pb = portalBase(useLocation().pathname)
  const { id } = useParams(); const qc = useQueryClient(); const toast = useToast(); const [text, setText] = useState(''); const [internal, setInternal] = useState(false); const [note, setNote] = useState('')
  const base = `/api/admin/support/tickets/${id}`
  const q = useQuery({ queryKey: ['support-admin-ticket', id], queryFn: () => d(api.get<View>(base)) })
  const set = (v: View) => { qc.setQueryData(['support-admin-ticket', id], v); qc.invalidateQueries({ queryKey: ['support-admin'] }); qc.invalidateQueries({ queryKey: ['support-stats'] }) }
  const err = (e: unknown) => toast('error', toApiError(e).message)
  const reply = useMutation({ mutationFn: () => d(api.post<View>(`${base}/messages`, { body: text.trim(), internal })), onSuccess: (v) => { set(v); setText('') }, onError: err })
  const status = useMutation({ mutationFn: (s: string) => d(api.put<View>(`${base}/status`, { status: s })), onSuccess: set, onError: err })
  const prio = useMutation({ mutationFn: (p: string) => d(api.put<View>(`${base}/priority`, { priority: p })), onSuccess: set, onError: err })
  const me = { data: useAppSelector((s) => s.auth.user) }
  const assign = useMutation({ mutationFn: (to: string | null) => d(api.post<View>(`${base}/assign`, { assignTo: to, note: note.trim() || undefined })), onSuccess: (v) => { set(v); setNote('') }, onError: err })
  if (q.isLoading) return <Spinner />
  if (q.error || !q.data) return <Alert>{toApiError(q.error).message}</Alert>
  const t = q.data.ticket; const closed = t.status === 'CLOSED'
  return (
    <div className="space-y-4"><Link to={`${pb}/support`} className="text-sm text-indigo-600 hover:underline">← Queue</Link>
      <div className="flex flex-wrap items-center gap-3"><h1 className="text-xl font-bold text-slate-900">{t.subject}</h1><StatusBadge s={t.status} /><Badge tone={t.priority === 'URGENT' ? 'red' : 'slate'}>{t.priority.toLowerCase()}</Badge></div>
      <p className="text-xs text-slate-500">{t.ticketNumber} · {t.userType.toLowerCase()} <span className="font-mono">{t.userId.slice(0, 8)}</span> · {label(t.categoryCode)}{t.orderNumber ? ` · order ${t.orderNumber}` : ''} · assigned to {t.assignedTo ? t.assignedTo.slice(0, 8) : 'nobody'}</p>
      <div className="grid gap-4 lg:grid-cols-[1fr_20rem]">
        <div className="space-y-4"><Thread v={q.data} />
          {closed ? <Alert kind="info">Closed tickets cannot be changed.</Alert> : <Card><label className="block text-sm font-medium text-slate-700">Reply<textarea className="mt-1 w-full rounded-lg border border-slate-300 px-3 py-2 text-sm" rows={4} maxLength={4000} value={text} onChange={(e) => setText(e.target.value)} /></label>
            <div className="mt-3 flex items-center justify-between"><label className="flex items-center gap-2 text-sm"><input type="checkbox" checked={internal} onChange={(e) => setInternal(e.target.checked)} />Internal note (not shown to the requester)</label><Button loading={reply.isPending} disabled={text.trim().length < 2} onClick={() => reply.mutate()}>{internal ? 'Add note' : 'Send reply'}</Button></div></Card>}</div>
        <div className="space-y-4">
          <Card title="Handle"><div className="space-y-3">
            <SelectField label="Status" value={t.status} disabled={closed} onChange={(e) => status.mutate(e.target.value)}>{['OPEN', 'IN_PROGRESS', 'WAITING_CUSTOMER', 'RESOLVED', 'CLOSED'].map((s) => <option key={s} value={s}>{label(s)}</option>)}</SelectField>
            <SelectField label="Priority" value={t.priority} disabled={closed} onChange={(e) => prio.mutate(e.target.value)}>{['LOW', 'NORMAL', 'HIGH', 'URGENT'].map((s) => <option key={s} value={s}>{label(s)}</option>)}</SelectField>
            <TextField label="Assignment note" value={note} onChange={(e) => setNote(e.target.value)} maxLength={200} />
            <div className="flex gap-2"><Button variant="secondary" disabled={closed || !me.data} onClick={() => assign.mutate(me.data!.id)}>Assign to me</Button><Button variant="secondary" disabled={closed || !t.assignedTo} onClick={() => assign.mutate(null)}>Unassign</Button></div></div></Card>
          <Card title="History"><ul className="space-y-1 text-xs text-slate-600">{q.data.history.map((h, i) => <li key={i}>{when(h.createdAt)} · {h.field.toLowerCase()} {h.fromValue ? `${label(h.fromValue)} → ` : ''}<b>{label(h.toValue)}</b> ({h.actor})</li>)}{q.data.assignments.map((a, i) => <li key={`a${i}`}>{when(a.createdAt)} · assigned to <b>{a.assignedTo ? a.assignedTo.slice(0, 8) : 'nobody'}</b>{a.note ? ` – ${a.note}` : ''}</li>)}</ul></Card>
        </div>
      </div>
    </div>
  )
}
