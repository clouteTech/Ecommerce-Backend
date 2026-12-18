import { useState } from 'react'
import { Link, useLocation, useNavigate, useParams } from 'react-router-dom'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { customerApi } from '../../services/customerApi'
import { toApiError } from '../../services/apiClient'
import { Alert, Badge, Button, Card, SelectField, Spinner, TextField } from '../../components/ui'
import { Modal, useToast } from '../../components/feedback'
import { DataTable, Pagination } from '../../components/Table'
import { portalBase } from './SellersPage'

const tone = (s: string) => (s === 'ACTIVE' ? 'green' : s === 'SUSPENDED' ? 'amber' : 'red') as 'green' | 'amber' | 'red'

export function CustomersPage() {
  const nav = useNavigate(); const base = portalBase(useLocation().pathname)
  const [q, setQ] = useState(''); const [status, setStatus] = useState(''); const [page, setPage] = useState(0)
  const stats = useQuery({ queryKey: ['customer-stats'], queryFn: customerApi.adminStats })
  const list = useQuery({ queryKey: ['customers', q, status, page], queryFn: () => customerApi.adminList({ q, status, page, size: 15 }), placeholderData: (p) => p })
  return (
    <div className="space-y-4">
      <div><h1 className="text-2xl font-bold text-slate-900">Customers</h1><p className="text-sm text-slate-500">Look up customers and manage their account status.</p></div>
      <div className="grid gap-3 sm:grid-cols-4">{(['total', 'active', 'suspended', 'closed'] as const).map((k) => <Card key={k}><p className="text-3xl font-bold">{stats.data?.[k] ?? '-'}</p><p className="text-xs capitalize text-slate-500">{k === 'total' ? 'All customers' : k}</p></Card>)}</div>
      <Card>
        <div className="mb-4 grid gap-3 sm:grid-cols-2"><TextField label="Search" placeholder="name or phone" value={q} onChange={(e) => { setQ(e.target.value); setPage(0) }} />
          <SelectField label="Status" value={status} onChange={(e) => { setStatus(e.target.value); setPage(0) }}><option value="">All</option><option>ACTIVE</option><option>SUSPENDED</option><option>CLOSED</option></SelectField></div>
        {list.error && <Alert>{toApiError(list.error).message}</Alert>}
        <DataTable loading={list.isLoading} rows={list.data?.items} rowKey={(c) => c.id} empty="No customers match your filters."
          columns={[{ header: 'Name', cell: (c) => <span className="font-medium">{c.fullName}</span> }, { header: 'Phone', cell: (c) => c.phone ?? '-' }, { header: 'Status', cell: (c) => <Badge tone={tone(c.status)}>{c.status}</Badge> },
            { header: 'Joined', cell: (c) => new Date(c.createdAt).toLocaleDateString() }, { header: '', cell: (c) => <Button variant="secondary" onClick={() => nav(`${base}/customers/${c.id}`)}>View</Button> }]} />
        {list.data && <Pagination page={page} size={15} total={list.data.total} onPage={setPage} />}
      </Card>
    </div>
  )
}

export function CustomerDetailPage() {
  const { id = '' } = useParams(); const base = portalBase(useLocation().pathname); const qc = useQueryClient(); const toast = useToast()
  const q = useQuery({ queryKey: ['customer', id], queryFn: () => customerApi.adminDetail(id) })
  const [target, setTarget] = useState<'ACTIVE' | 'SUSPENDED' | 'CLOSED' | null>(null); const [reason, setReason] = useState('')
  const m = useMutation({ mutationFn: () => customerApi.adminSetStatus(id, { status: target!, reason: reason.trim() }), onSuccess: (p) => { qc.invalidateQueries({ queryKey: ['customer', id] }); qc.invalidateQueries({ queryKey: ['customers'] }); qc.invalidateQueries({ queryKey: ['customer-stats'] }); toast('success', `Customer is now ${p.status}`); setTarget(null); setReason('') } })
  if (q.isLoading) return <Spinner />
  if (q.error || !q.data) return <Alert>{q.error ? toApiError(q.error).message : 'Not found'}</Alert>
  const { profile: p, email, username, addresses, wishlistCount, activity } = q.data
  return (
    <div className="space-y-5">
      <div><Link to={`${base}/customers`} className="text-sm text-indigo-600 hover:underline">← All customers</Link><div className="mt-1 flex flex-wrap items-center justify-between gap-2"><h1 className="text-2xl font-bold text-slate-900">{p.fullName}</h1><Badge tone={tone(p.status)}>{p.status}</Badge></div></div>
      <div className="grid gap-4 md:grid-cols-2">
        <Card title="Account"><dl className="space-y-2 text-sm"><div className="flex justify-between"><dt className="text-slate-500">Username</dt><dd>{username ?? '-'}</dd></div><div className="flex justify-between"><dt className="text-slate-500">Email</dt><dd>{email ?? '-'}</dd></div>
          <div className="flex justify-between"><dt className="text-slate-500">Phone</dt><dd>{p.phone ?? '-'}</dd></div><div className="flex justify-between"><dt className="text-slate-500">Joined</dt><dd>{new Date(p.createdAt).toLocaleDateString()}</dd></div><div className="flex justify-between"><dt className="text-slate-500">Wishlist items</dt><dd>{wishlistCount}</dd></div></dl>
          {p.status !== 'CLOSED' && <div className="mt-4 flex gap-2">{p.status === 'ACTIVE' ? <Button variant="danger" onClick={() => setTarget('SUSPENDED')}>Suspend</Button> : <Button onClick={() => setTarget('ACTIVE')}>Reactivate</Button>}<Button variant="secondary" onClick={() => setTarget('CLOSED')}>Close account</Button></div>}</Card>
        <Card title="Addresses">{addresses.length === 0 ? <p className="text-sm text-slate-500">No saved addresses.</p> : <ul className="space-y-2 text-sm">{addresses.map((a) => <li key={a.id}><span className="font-medium">{a.label}</span> {a.defaultAddress && <Badge tone="green">Default</Badge>}<br />{a.recipientName}, {a.line1}, {a.city}, {a.state} {a.postalCode}</li>)}</ul>}</Card>
      </div>
      <Card title="Activity and audit history"><ul className="divide-y text-sm">{activity.map((a) => <li key={a.id} className="flex justify-between py-2"><span><span className="font-mono text-xs text-slate-400">{a.action}</span> {a.detail}</span><span className="text-xs text-slate-400">{new Date(a.createdAt).toLocaleString()}</span></li>)}</ul></Card>
      {target && <Modal title={target === 'ACTIVE' ? 'Reactivate customer' : target === 'SUSPENDED' ? 'Suspend customer' : 'Close account'} onClose={() => setTarget(null)}><div className="space-y-4">
        {m.error && <Alert>{toApiError(m.error).message}</Alert>}{target !== 'ACTIVE' && <p className="text-sm text-slate-600">The customer is signed out everywhere and cannot sign in.</p>}
        <TextField label="Reason (kept in the audit history)" value={reason} onChange={(e) => setReason(e.target.value)} maxLength={300} />
        <div className="flex justify-end gap-2"><Button variant="secondary" onClick={() => setTarget(null)}>Cancel</Button><Button variant={target === 'ACTIVE' ? 'primary' : 'danger'} disabled={reason.trim().length < 3} loading={m.isPending} onClick={() => m.mutate()}>Confirm</Button></div></div></Modal>}
    </div>
  )
}
