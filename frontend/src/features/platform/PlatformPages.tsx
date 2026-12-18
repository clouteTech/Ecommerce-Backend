import { useState } from 'react'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { api, toApiError } from '../../services/apiClient'
import { Alert, Badge, Button, Card, SelectField, Spinner, TextField } from '../../components/ui'
import { Modal, useToast } from '../../components/feedback'
import { DataTable, Pagination } from '../../components/Table'
import { useAppSelector } from '../../store'

const d = <T,>(p: Promise<{ data: T }>) => p.then((r) => r.data)
type Row = Record<string, unknown> & { id?: string }
interface Paged { items: Row[]; page: number; size: number; total: number; totalPages: number }
const s = (v: unknown) => (v == null ? '' : String(v))
const when = (v: unknown) => (v ? new Date(s(v)).toLocaleString() : '-')

const cfg = {
  settings: () => d(api.get<Row[]>('/api/admin/config/settings')), system: () => d(api.get<Row[]>('/api/admin/config/system')), security: () => d(api.get<Row[]>('/api/admin/config/security')),
  flags: () => d(api.get<Row[]>('/api/admin/config/flags')), requests: (status: string) => d(api.get<Row[]>('/api/admin/config/requests', { params: { status: status || undefined } })), health: () => d(api.get<Row[]>('/api/admin/config/health')),
  setSetting: (k: string, value: string) => d(api.put(`/api/admin/config/settings/${k}`, { value })),
  changeSystem: (k: string, value: string, reason?: string) => d(api.put<{ applied: boolean; message?: string }>(`/api/admin/config/system/${k}`, { value, reason })),
  changeSecurity: (k: string, value: string, reason?: string) => d(api.put<{ applied: boolean; message?: string }>(`/api/admin/config/security/${k}`, { value, reason })),
  setFlag: (k: string, enabled: boolean, rolloutPercent: number) => d(api.put(`/api/admin/config/flags/${k}`, { enabled, rolloutPercent })),
  createFlag: (b: { key: string; description: string; enabled: boolean }) => d(api.post('/api/admin/config/flags', b)),
  decide: (id: string, approve: boolean, note?: string) => d(api.post(`/api/admin/config/requests/${id}/decision`, { approve, note })),
  searchStatus: () => d(api.get<Record<string, unknown>>('/api/admin/search/status')), reindex: () => d(api.post<{ indexed: number }>('/api/admin/search/reindex')),
}

function EditValue({ title, item, onSave, onClose, asking }: { title: string; item: Row; onSave: (v: string, reason: string) => Promise<unknown>; onClose: () => void; asking?: boolean }) {
  const [v, setV] = useState(s(item.value)); const [reason, setReason] = useState(''); const [err, setErr] = useState<string | null>(null); const [busy, setBusy] = useState(false)
  const bool = item.valueType === 'BOOLEAN'
  return (
    <Modal title={title} onClose={onClose}>
      <form className="space-y-4" onSubmit={async (e) => { e.preventDefault(); setBusy(true); setErr(null); try { await onSave(v, reason); onClose() } catch (x) { setErr(toApiError(x).message) } finally { setBusy(false) } }}>
        {err && <Alert>{err}</Alert>}
        {s(item.description) && <p className="text-sm text-slate-600">{s(item.description)}</p>}
        {bool ? <SelectField label="Value" value={v} onChange={(e) => setV(e.target.value)}><option>true</option><option>false</option></SelectField> : <TextField label="Value" value={v} onChange={(e) => setV(e.target.value)} maxLength={500} hint={item.min != null ? `Allowed range ${s(item.min)} to ${s(item.max)}` : undefined} />}
        {asking && <TextField label="Reason for the change" value={reason} onChange={(e) => setReason(e.target.value)} maxLength={300} />}
        {asking && <Alert kind="info">This change is sent to a second administrator for approval; it takes effect only once approved.</Alert>}
        <div className="flex justify-end gap-2"><Button variant="secondary" type="button" onClick={onClose}>Cancel</Button><Button type="submit" loading={busy} disabled={v.trim() === '' || v === s(item.value)}>{asking ? 'Request change' : 'Save'}</Button></div>
      </form>
    </Modal>
  )
}

function ConfigTable({ kind }: { kind: 'settings' | 'system' | 'security' }) {
  const qc = useQueryClient(); const toast = useToast(); const q = useQuery({ queryKey: ['cfg', kind], queryFn: cfg[kind] }); const [edit, setEdit] = useState<Row | null>(null)
  const save = async (v: string, reason: string) => {
    if (kind === 'settings') { await cfg.setSetting(s(edit!.key), v); toast('success', 'Saved') }
    else { const r = await (kind === 'system' ? cfg.changeSystem : cfg.changeSecurity)(s(edit!.key), v, reason || undefined); toast('success', r.applied ? 'Saved' : (r.message ?? 'Sent for approval')); qc.invalidateQueries({ queryKey: ['cfg-requests'] }) }
    qc.invalidateQueries({ queryKey: ['cfg', kind] })
  }
  const asking = edit != null && (kind === 'security' || (kind === 'system' && edit.requiresApproval === true))
  return (
    <Card>{q.error && <Alert>{toApiError(q.error).message}</Alert>}
      {kind === 'security' && <div className="mb-3"><Alert kind="info">Security values always need a second administrator's approval. Identity applies its own start-up values until it is wired to read these; the Account security and lockout rules in force are those shown in the project documentation.</Alert></div>}
      <DataTable loading={q.isLoading} rows={q.data} rowKey={(r) => s(r.key)} empty="Nothing configured."
        columns={[{ header: 'Key', cell: (r) => <span className="font-mono text-xs">{s(r.key)}</span> }, { header: 'Value', cell: (r) => <b>{s(r.value)}</b> }, ...(kind === 'system' ? [{ header: 'Category', cell: (r: Row) => s(r.category) }, { header: 'Approval', cell: (r: Row) => r.requiresApproval ? <Badge tone="amber">needs approval</Badge> : <Badge tone="green">direct</Badge> }] : [{ header: 'Description', cell: (r: Row) => <span className="text-xs text-slate-600">{s(r.description)}</span> }]),
          { header: 'Changed', cell: (r) => <span className="text-xs text-slate-500">{when(r.updatedAt)} · {s(r.updatedBy).slice(0, 8)}</span> }, { header: '', cell: (r) => <Button variant="secondary" aria-label={`Edit ${s(r.key)}`} onClick={() => setEdit(r)}>Edit</Button> }]} />
      {edit && <EditValue title={`Edit ${s(edit.key)}`} item={edit} asking={asking} onSave={save} onClose={() => setEdit(null)} />}</Card>
  )
}

function Flags() {
  const qc = useQueryClient(); const toast = useToast(); const q = useQuery({ queryKey: ['cfg', 'flags'], queryFn: cfg.flags }); const [adding, setAdding] = useState(false); const [f, setF] = useState({ key: '', description: '', enabled: false })
  const set = useMutation({ mutationFn: (v: { k: string; enabled: boolean; pct: number }) => cfg.setFlag(v.k, v.enabled, v.pct), onSuccess: () => qc.invalidateQueries({ queryKey: ['cfg', 'flags'] }), onError: (e) => toast('error', toApiError(e).message) })
  const add = useMutation({ mutationFn: () => cfg.createFlag(f), onSuccess: () => { qc.invalidateQueries({ queryKey: ['cfg', 'flags'] }); toast('success', 'Flag created'); setAdding(false); setF({ key: '', description: '', enabled: false }) } })
  return (
    <Card><div className="mb-3 flex justify-end"><Button variant="secondary" onClick={() => setAdding(true)}>New flag</Button></div>{q.error && <Alert>{toApiError(q.error).message}</Alert>}
      <DataTable loading={q.isLoading} rows={q.data} rowKey={(r) => s(r.key)} empty="No flags."
        columns={[{ header: 'Flag', cell: (r) => <div><span className="font-mono text-xs">{s(r.key)}</span><div className="text-xs text-slate-500">{s(r.description)}</div></div> },
          { header: 'On', cell: (r) => <label className="flex items-center gap-2 text-sm"><input type="checkbox" aria-label={`Enable ${s(r.key)}`} checked={r.enabled === true} onChange={(e) => set.mutate({ k: s(r.key), enabled: e.target.checked, pct: Number(r.rolloutPercent) })} />{r.enabled ? 'enabled' : 'disabled'}</label> },
          { header: 'Rollout', cell: (r) => <select aria-label={`Rollout for ${s(r.key)}`} className="rounded border border-slate-300 px-2 py-1 text-sm" value={Number(r.rolloutPercent)} onChange={(e) => set.mutate({ k: s(r.key), enabled: r.enabled === true, pct: Number(e.target.value) })}>{[0, 10, 25, 50, 75, 100].map((n) => <option key={n} value={n}>{n}%</option>)}</select> }]} />
      {adding && <Modal title="New feature flag" onClose={() => setAdding(false)}><form className="space-y-3" onSubmit={(e) => { e.preventDefault(); add.mutate() }}>{add.error && <Alert>{toApiError(add.error).message}</Alert>}
        <TextField label="Key" value={f.key} onChange={(e) => setF({ ...f, key: e.target.value })} hint="lower-case letters, digits and _" /><TextField label="Description" value={f.description} onChange={(e) => setF({ ...f, description: e.target.value })} />
        <label className="flex items-center gap-2 text-sm"><input type="checkbox" checked={f.enabled} onChange={(e) => setF({ ...f, enabled: e.target.checked })} />Enabled</label>
        <div className="flex justify-end gap-2"><Button variant="secondary" type="button" onClick={() => setAdding(false)}>Cancel</Button><Button type="submit" loading={add.isPending} disabled={!/^[a-z][a-z0-9_]{2,59}$/.test(f.key) || f.description.length < 3}>Create</Button></div></form></Modal>}</Card>
  )
}

function Requests() {
  const qc = useQueryClient(); const toast = useToast(); const me = useAppSelector((x) => x.auth.user)!; const [status, setStatus] = useState('PENDING'); const [target, setTarget] = useState<{ id: string; approve: boolean } | null>(null); const [note, setNote] = useState('')
  const q = useQuery({ queryKey: ['cfg-requests', status], queryFn: () => cfg.requests(status) })
  const m = useMutation({ mutationFn: () => cfg.decide(target!.id, target!.approve, note.trim() || undefined), onSuccess: () => { qc.invalidateQueries({ queryKey: ['cfg-requests'] }); qc.invalidateQueries({ queryKey: ['cfg'] }); toast('success', target!.approve ? 'Approved and applied' : 'Rejected'); setTarget(null); setNote('') } })
  return (
    <Card><div className="mb-3 w-56"><SelectField label="Status" value={status} onChange={(e) => setStatus(e.target.value)}><option value="">All</option><option>PENDING</option><option>APPROVED</option><option>REJECTED</option></SelectField></div>{q.error && <Alert>{toApiError(q.error).message}</Alert>}
      <DataTable loading={q.isLoading} rows={q.data} rowKey={(r) => s(r.id)} empty="No change requests." columns={[{ header: 'Key', cell: (r) => <span className="font-mono text-xs">{s(r.key)}</span> }, { header: 'Change', cell: (r) => <span>{s(r.oldValue)} → <b>{s(r.newValue)}</b></span> }, { header: 'Requested', cell: (r) => <span className="text-xs">{when(r.requestedAt)}<br />{s(r.reason)}</span> }, { header: 'Status', cell: (r) => <Badge tone={r.status === 'APPROVED' ? 'green' : r.status === 'REJECTED' ? 'red' : 'amber'}>{s(r.status)}</Badge> },
        { header: '', cell: (r) => r.status === 'PENDING' ? (r.requestedBy === me.id ? <span className="text-xs text-slate-500">Waiting for another administrator</span> : <div className="flex gap-1"><Button aria-label={`Approve change to ${s(r.key)}`} onClick={() => setTarget({ id: s(r.id), approve: true })}>Approve</Button><Button variant="danger" aria-label={`Reject change to ${s(r.key)}`} onClick={() => setTarget({ id: s(r.id), approve: false })}>Reject</Button></div>) : null }]} />
      {target && <Modal title={target.approve ? 'Approve change' : 'Reject change'} onClose={() => setTarget(null)}><div className="space-y-4">{m.error && <Alert>{toApiError(m.error).message}</Alert>}<TextField label={target.approve ? 'Note (optional)' : 'Reason (required)'} value={note} onChange={(e) => setNote(e.target.value)} /><div className="flex justify-end gap-2"><Button variant="secondary" onClick={() => setTarget(null)}>Cancel</Button><Button variant={target.approve ? 'primary' : 'danger'} disabled={!target.approve && note.trim().length < 3} loading={m.isPending} onClick={() => m.mutate()}>{target.approve ? 'Approve' : 'Reject'}</Button></div></div></Modal>}</Card>
  )
}

function Health() {
  const q = useQuery({ queryKey: ['sys-health'], queryFn: cfg.health, refetchInterval: 15_000 }); const st = useQuery({ queryKey: ['search-status'], queryFn: cfg.searchStatus, retry: false }); const toast = useToast(); const qc = useQueryClient()
  const re = useMutation({ mutationFn: cfg.reindex, onSuccess: (r) => { toast('success', `${r.indexed} products indexed`); qc.invalidateQueries({ queryKey: ['search-status'] }) }, onError: (e) => toast('error', toApiError(e).message) })
  const up = q.data?.filter((r) => r.status === 'UP').length ?? 0
  return (
    <div className="space-y-4"><Card title={`Services ${q.data ? `(${up} of ${q.data.length} up)` : ''}`}>{q.error && <Alert>{toApiError(q.error).message}</Alert>}{q.isLoading ? <Spinner /> : <div className="grid gap-2 sm:grid-cols-2 lg:grid-cols-4">{q.data?.map((r) => <div key={s(r.service)} className="flex items-center justify-between rounded-lg border border-slate-200 p-2 text-sm"><span>{s(r.service)}<span className="ml-1 text-xs text-slate-400">:{s(r.port)}</span></span><Badge tone={r.status === 'UP' ? 'green' : 'red'}>{s(r.status)} {r.status === 'UP' ? `${s(r.ms)}ms` : ''}</Badge></div>)}</div>}</Card>
      <Card title="Search index">{st.data ? <div className="space-y-2 text-sm"><p>OpenSearch <Badge tone={st.data.opensearch === 'UP' ? 'green' : 'red'}>{s(st.data.opensearch)}</Badge> · indexed {s(st.data.indexed)} of {s(st.data.published)} published products · last sync {s(st.data.lastSync)}</p>{s(st.data.lastError) && <Alert>{s(st.data.lastError)}</Alert>}<Button variant="secondary" loading={re.isPending} onClick={() => re.mutate()}>Rebuild search index</Button></div> : st.error ? <Alert>{toApiError(st.error).message}</Alert> : <Spinner />}</Card></div>
  )
}

export function ConfigPage() {
  const [tab, setTab] = useState<'settings' | 'system' | 'security' | 'flags' | 'requests' | 'health'>('settings')
  const tabs: [typeof tab, string][] = [['settings', 'Site settings'], ['system', 'System rules'], ['security', 'Security policy'], ['flags', 'Feature flags'], ['requests', 'Change requests'], ['health', 'System health']]
  return (
    <div className="space-y-4"><div><h1 className="text-2xl font-bold text-slate-900">Platform configuration</h1><p className="text-sm text-slate-500">Settings, rules, feature flags and system health. Sensitive changes need a second administrator.</p></div>
      <div role="tablist" className="flex flex-wrap gap-2 border-b border-slate-200">{tabs.map(([k, l]) => <button key={k} role="tab" aria-selected={tab === k} onClick={() => setTab(k)} className={`-mb-px border-b-2 px-3 py-2 text-sm font-medium ${tab === k ? 'border-indigo-600 text-indigo-600' : 'border-transparent text-slate-500 hover:text-slate-800'}`}>{l}</button>)}</div>
      {tab === 'settings' && <ConfigTable kind="settings" />}{tab === 'system' && <ConfigTable kind="system" />}{tab === 'security' && <ConfigTable kind="security" />}{tab === 'flags' && <Flags />}{tab === 'requests' && <Requests />}{tab === 'health' && <Health />}</div>
  )
}

// ---------------- audit ----------------
const audit = { get: (path: string, params: Record<string, unknown>) => d(api.get<Paged>(`/api/admin/audit/${path}`, { params })), stats: () => d(api.get<{ total: number; last24h: number; securityWarnings: number; bySource: Row[]; topTypes: Row[] }>('/api/admin/audit/stats')) }

export function AuditPage() {
  const [tab, setTab] = useState<'logs' | 'admin-activity' | 'security' | 'config-changes'>('logs'); const [source, setSource] = useState(''); const [q, setQ] = useState(''); const [page, setPage] = useState(0)
  const stats = useQuery({ queryKey: ['audit-stats'], queryFn: audit.stats })
  const list = useQuery({ queryKey: ['audit', tab, source, q, page], queryFn: () => audit.get(tab, tab === 'logs' ? { source: source || undefined, q: q || undefined, page, size: 15 } : { page, size: 15 }), placeholderData: (p) => p })
  const cols = {
    logs: [{ header: 'When', cell: (r: Row) => when(r.occurred_at) }, { header: 'Source', cell: (r: Row) => s(r.source_service) }, { header: 'Event', cell: (r: Row) => <span className="font-mono text-xs">{s(r.event_type)}</span> }, { header: 'Summary', cell: (r: Row) => s(r.summary) }],
    'admin-activity': [{ header: 'When', cell: (r: Row) => when(r.created_at) }, { header: 'Admin / source', cell: (r: Row) => <span className="font-mono text-xs">{s(r.admin_user_id).slice(0, 18)}</span> }, { header: 'Action', cell: (r: Row) => s(r.action) }, { header: 'Detail', cell: (r: Row) => s(r.detail) }],
    security: [{ header: 'When', cell: (r: Row) => when(r.created_at) }, { header: 'Event', cell: (r: Row) => <span className="font-mono text-xs">{s(r.event_type)}</span> }, { header: 'Severity', cell: (r: Row) => <Badge tone={r.severity === 'INFO' ? 'slate' : 'red'}>{s(r.severity)}</Badge> }, { header: 'User', cell: (r: Row) => <span className="font-mono text-xs">{s(r.user_id).slice(0, 8)}</span> }],
    'config-changes': [{ header: 'When', cell: (r: Row) => when(r.created_at) }, { header: 'Key', cell: (r: Row) => <span className="font-mono text-xs">{s(r.config_key)}</span> }, { header: 'Change', cell: (r: Row) => <span>{s(r.old_value)} → <b>{s(r.new_value)}</b></span> }, { header: 'By', cell: (r: Row) => <span className="font-mono text-xs">{s(r.changed_by).slice(0, 8)}</span> }],
  }[tab]
  const tabs: [typeof tab, string][] = [['logs', 'All events'], ['admin-activity', 'Admin activity'], ['security', 'Security'], ['config-changes', 'Configuration changes']]
  return (
    <div className="space-y-4"><div><h1 className="text-2xl font-bold text-slate-900">Audit trail</h1><p className="text-sm text-slate-500">An append-only record of what happened, by whom and when. Records cannot be edited or deleted.</p></div>
      <div className="grid gap-3 sm:grid-cols-3"><Card><p className="text-3xl font-bold">{stats.data?.total ?? '-'}</p><p className="text-xs text-slate-500">Events recorded</p></Card><Card><p className="text-3xl font-bold">{stats.data?.last24h ?? '-'}</p><p className="text-xs text-slate-500">Last 24 hours</p></Card><Card><p className="text-3xl font-bold">{stats.data?.securityWarnings ?? '-'}</p><p className="text-xs text-slate-500">Security warnings (7 days)</p></Card></div>
      <div role="tablist" className="flex flex-wrap gap-2 border-b border-slate-200">{tabs.map(([k, l]) => <button key={k} role="tab" aria-selected={tab === k} onClick={() => { setTab(k); setPage(0) }} className={`-mb-px border-b-2 px-3 py-2 text-sm font-medium ${tab === k ? 'border-indigo-600 text-indigo-600' : 'border-transparent text-slate-500'}`}>{l}</button>)}</div>
      <Card>{tab === 'logs' && <div className="mb-3 grid gap-3 sm:grid-cols-2"><SelectField label="Source service" value={source} onChange={(e) => { setSource(e.target.value); setPage(0) }}><option value="">All</option>{stats.data?.bySource.map((b) => <option key={s(b.source)}>{s(b.source)}</option>)}</SelectField><TextField label="Search (text, order id, user id)" value={q} onChange={(e) => { setQ(e.target.value); setPage(0) }} /></div>}
        {list.error && <Alert>{toApiError(list.error).message}</Alert>}
        <DataTable loading={list.isLoading} rows={list.data?.items} rowKey={(r) => s(r.id)} empty="No records." columns={cols} />{list.data && <Pagination page={page} size={15} total={list.data.total} onPage={setPage} />}</Card></div>
  )
}

// ---------------- reports ----------------
export function ReportsPage() {
  const ord = useQuery({ queryKey: ['order-analytics'], queryFn: () => d(api.get<{ orders: number; revenue: number; byStatus: Record<string, number> }>('/api/admin/orders/analytics')), retry: false })
  const pay = useQuery({ queryKey: ['pay-report'], queryFn: () => d(api.get<{ collected: number; refunded: number; provider: string; byStatus: Record<string, number> }>('/api/admin/payments/report')), retry: false })
  const inv = useQuery({ queryKey: ['inv-summary', 'admin'], queryFn: () => d(api.get<Record<string, number>>('/api/admin/inventory/summary')), retry: false })
  const cus = useQuery({ queryKey: ['customer-stats'], queryFn: () => d(api.get<Record<string, number>>('/api/admin/customers/stats')), retry: false })
  const gst = useQuery({ queryKey: ['guest-stats'], queryFn: () => d(api.get<{ sessionsToday: number; activeSessions: number; converted: number; total: number; topSearches: Row[]; topProducts: Row[] }>('/api/admin/guest/stats')), retry: false })
  const fin = useQuery({ queryKey: ['fin-report'], queryFn: () => d(api.get<{ commissionEarned: number; grossDelivered: number; payablePending: number; paidOut: number }>('/api/admin/finance/report')), retry: false })
  const inr = (n?: number) => (n == null ? '-' : new Intl.NumberFormat('en-IN', { style: 'currency', currency: 'INR' }).format(n))
  const tile = (l: string, v: string | number | undefined) => <Card key={l}><p className="text-2xl font-bold">{v ?? '-'}</p><p className="text-xs text-slate-500">{l}</p></Card>
  const note = (q: { error: unknown }) => q.error ? <p className="text-xs text-red-600">{toApiError(q.error).message}</p> : null
  return (
    <div className="space-y-5"><div><h1 className="text-2xl font-bold text-slate-900">Reports</h1><p className="text-sm text-slate-500">Live figures from every service.</p></div>
      <section><h2 className="mb-2 font-semibold text-slate-900">Sales and orders</h2><div className="grid gap-3 sm:grid-cols-2 lg:grid-cols-4">{tile('Orders', ord.data?.orders)}{tile('Revenue (confirmed)', ord.data && inr(ord.data.revenue))}{tile('Delivered', ord.data?.byStatus.delivered)}{tile('Cancelled', ord.data?.byStatus.cancelled)}</div>{note(ord)}</section>
      <section><h2 className="mb-2 font-semibold text-slate-900">Payments</h2><div className="grid gap-3 sm:grid-cols-2 lg:grid-cols-4">{tile('Collected', pay.data && inr(pay.data.collected))}{tile('Refunded', pay.data && inr(pay.data.refunded))}{tile('Successful', pay.data?.byStatus.success)}{tile('Failed', pay.data?.byStatus.failed)}</div>{pay.data && <p className="mt-1 text-xs text-slate-500">Payment provider: {pay.data.provider} (simulator: no real money moves)</p>}{note(pay)}</section>
      <section><h2 className="mb-2 font-semibold text-slate-900">Inventory</h2><div className="grid gap-3 sm:grid-cols-2 lg:grid-cols-4">{tile('Stock records', inv.data?.skus)}{tile('Units on hand', inv.data?.unitsOnHand)}{tile('Low stock', inv.data?.lowStock)}{tile('Out of stock', inv.data?.outOfStock)}</div>{note(inv)}</section>
      <section><h2 className="mb-2 font-semibold text-slate-900">Customers and visitors</h2><div className="grid gap-3 sm:grid-cols-2 lg:grid-cols-4">{tile('Customers', cus.data?.total)}{tile('Active customers', cus.data?.active)}{tile('Visitor sessions today', gst.data?.sessionsToday)}{tile('Visitors who signed up', gst.data?.converted)}</div>
        {gst.data && gst.data.topSearches.length > 0 && <p className="mt-2 text-sm text-slate-600">Top searches: {gst.data.topSearches.map((x) => `${s(x.term)} (${s(x.searches)})`).join(', ')}</p>}{note(cus)}</section>
      <section><h2 className="mb-2 font-semibold text-slate-900">Seller finance</h2><div className="grid gap-3 sm:grid-cols-2 lg:grid-cols-4">{tile('Gross delivered', fin.data && inr(fin.data.grossDelivered))}{tile('Commission earned', fin.data && inr(fin.data.commissionEarned))}{tile('Payable (pending)', fin.data && inr(fin.data.payablePending))}{tile('Paid out', fin.data && inr(fin.data.paidOut))}</div>{note(fin)}</section></div>
  )
}
