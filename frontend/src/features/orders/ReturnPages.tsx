import { ReturnPickupCard } from './FulfilmentExtras'
import { useState } from 'react'
import { Link, useLocation, useNavigate, useParams } from 'react-router-dom'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import StoreLayout from '../../layouts/StoreLayout'
import { REASONS, returnActions, returnsApi, type ReturnView } from '../../services/fulfilmentApi'
import { inr } from '../../services/catalogApi'
import { toApiError } from '../../services/apiClient'
import { Alert, Badge, Button, Card, SelectField, Spinner, TextField } from '../../components/ui'
import { Modal, useToast } from '../../components/feedback'
import { DataTable, Pagination } from '../../components/Table'
import { label } from '../store/OrderPages'
import { portalBase } from '../admin/SellersPage'

const tone = (s: string) => (s === 'REFUNDED' ? 'green' : s === 'REJECTED' || s === 'CLOSED' || s === 'CANCELLED' ? 'red' : 'amber') as 'green' | 'red' | 'amber'

function History({ v }: { v: ReturnView }) { return <ol className="space-y-2 text-sm">{v.history.map((h) => <li key={h.id} className="border-l-2 border-indigo-200 pl-3"><div className="font-medium">{label(h.toStatus)}</div><div className="text-slate-600">{h.note}</div><div className="text-xs text-slate-400">{new Date(h.createdAt).toLocaleString()} · {h.actor}</div></li>)}</ol> }

function Detail({ v }: { v: ReturnView }) {
  const r = v.ret
  return (
    <div className="space-y-4">
      <div className="flex flex-wrap items-center gap-2"><Badge tone={tone(r.status)}>{label(r.status)}</Badge><span className="text-sm text-slate-600">Order {r.orderNumber} · {REASONS.find((x) => x[0] === r.reason)?.[1]}</span></div>
      {r.comments && <p className="text-sm text-slate-700">“{r.comments}”</p>}
      <ul className="divide-y rounded-lg border text-sm">{v.items.map((i) => <li key={i.id} className="flex justify-between p-2"><span>{i.title} × {i.quantity}</span><span>{inr(i.refundAmount)}</span></li>)}</ul>
      <p className="text-sm font-semibold">Refund value: {inr(r.refundAmount)}</p>
      {v.refund && <Alert kind={v.refund.status === 'FAILED' ? 'error' : v.refund.status === 'COMPLETED' ? 'success' : 'info'}>Refund {label(v.refund.status).toLowerCase()}{v.refund.failureReason ? `: ${v.refund.failureReason}` : ''}</Alert>}
      <History v={v} />
    </div>
  )
}

/** Customer: choose items from a delivered order and ask for a return. */
export function ReturnRequestModal({ orderId, onClose }: { orderId: string; onClose: () => void }) {
  const qc = useQueryClient(); const toast = useToast(); const nav = useNavigate()
  const el = useQuery({ queryKey: ['eligibility', orderId], queryFn: () => returnActions.eligibility(orderId) })
  const [qty, setQty] = useState<Record<string, number>>({}); const [reason, setReason] = useState('DEFECTIVE'); const [comments, setComments] = useState('')
  const chosen = Object.entries(qty).filter(([, n]) => n > 0)
  const m = useMutation({ mutationFn: () => returnActions.request({ orderId, items: chosen.map(([orderItemId, quantity]) => ({ orderItemId, quantity })), reason, comments: comments.trim() || undefined }), onSuccess: (r) => { qc.invalidateQueries({ queryKey: ['my-returns'] }); toast('success', 'Return requested'); onClose(); nav(r.length === 1 ? `/returns/${r[0].ret.id}` : '/returns') } })
  return (
    <Modal title="Return items" onClose={onClose} wide>
      {el.isLoading ? <Spinner /> : (
        <div className="space-y-4">
          {m.error && <Alert>{toApiError(m.error).message}</Alert>}
          <ul className="divide-y rounded-lg border text-sm">{el.data?.map((i) => (
            <li key={i.orderItemId} className="flex items-center justify-between gap-2 p-2"><span>{i.title}<br /><span className="text-xs text-slate-500">{i.eligible ? `You can return up to ${i.returnable}` : i.why}</span></span>
              {i.eligible && <select aria-label={`Quantity to return for ${i.title}`} className="rounded border border-slate-300 px-2 py-1" value={qty[i.orderItemId] ?? 0} onChange={(e) => setQty({ ...qty, [i.orderItemId]: Number(e.target.value) })}>{Array.from({ length: i.returnable + 1 }, (_, n) => <option key={n} value={n}>{n}</option>)}</select>}</li>))}</ul>
          <SelectField label="Reason" value={reason} onChange={(e) => setReason(e.target.value)}>{REASONS.map(([k, l]) => <option key={k} value={k}>{l}</option>)}</SelectField>
          <TextField label="Comments (optional)" value={comments} onChange={(e) => setComments(e.target.value)} maxLength={500} />
          <div className="flex justify-end gap-2"><Button variant="secondary" onClick={onClose}>Close</Button><Button disabled={chosen.length === 0} loading={m.isPending} onClick={() => m.mutate()}>Request return</Button></div>
        </div>)}
    </Modal>
  )
}

export function MyReturnsPage() {
  const [page, setPage] = useState(0); const list = useQuery({ queryKey: ['my-returns', page], queryFn: () => returnsApi('customer').list({ page, size: 8 }), placeholderData: (p) => p })
  return (
    <StoreLayout><h1 className="mb-4 text-2xl font-bold text-slate-900">My returns and refunds</h1>
      {list.isLoading ? <Spinner /> : list.error ? <Alert>{toApiError(list.error).message}</Alert> : list.data?.items.length === 0 ? <Card><p className="text-slate-600">You have no returns. Open a delivered order and choose “Return items”.</p></Card> : (
        <ul className="space-y-3">{list.data?.items.map((r) => <li key={r.id}><Link to={`/returns/${r.id}`} className="flex flex-wrap items-center justify-between gap-2 rounded-xl border border-slate-200 bg-white p-4 hover:border-indigo-400"><div><div className="font-semibold">Order {r.orderNumber}</div><div className="text-xs text-slate-500">{new Date(r.createdAt).toLocaleString()}</div></div><div className="flex items-center gap-3"><Badge tone={tone(r.status)}>{label(r.status)}</Badge><span className="font-bold">{inr(r.refundAmount)}</span></div></Link></li>)}</ul>)}
      {list.data && <Pagination page={page} size={8} total={list.data.total} onPage={setPage} />}</StoreLayout>
  )
}

export function MyReturnPage() {
  const { id = '' } = useParams(); const qc = useQueryClient(); const toast = useToast(); const q = useQuery({ queryKey: ['my-return', id], queryFn: () => returnsApi('customer').one(id) })
  const cancel = useMutation({ mutationFn: () => returnActions.cancel(id), onSuccess: (v) => { qc.setQueryData(['my-return', id], v); qc.invalidateQueries({ queryKey: ['my-returns'] }); toast('success', 'Return cancelled') }, onError: (e) => toast('error', toApiError(e).message) })
  if (q.isLoading) return <StoreLayout><Spinner /></StoreLayout>; if (q.error || !q.data) return <StoreLayout><Alert>{toApiError(q.error).message}</Alert></StoreLayout>
  return <StoreLayout><Link to="/returns" className="text-sm text-indigo-600 hover:underline">← My returns</Link><h1 className="mb-4 text-2xl font-bold text-slate-900">Return for order {q.data.ret.orderNumber}</h1><Card><Detail v={q.data} />{q.data.ret.status === 'REQUESTED' && <div className="mt-4"><Button variant="danger" loading={cancel.isPending} onClick={() => cancel.mutate()}>Cancel return request</Button></div>}
    {q.data.ret.status === 'APPROVED' && <p className="mt-3 text-sm text-slate-600">Your return was approved. Book a pickup below (or send the item back yourself); the refund starts once the seller receives and inspects it.</p>}</Card><div className="mt-4"><ReturnPickupCard returnId={id} returnStatus={q.data.ret.status} scope="customer" /></div></StoreLayout>
}

// ---------------- seller + admin work queue (same screen, different scope) ----------------
function Actions({ scope, v, onDone }: { scope: 'seller' | 'admin'; v: ReturnView; onDone: (v: ReturnView) => void }) {
  const toast = useToast(); const [note, setNote] = useState(''); const [restock, setRestock] = useState(true)
  const ok = (r: ReturnView) => { onDone(r); toast('success', `Return is now ${label(r.ret.status)}`) }
  const err = (e: unknown) => toast('error', toApiError(e).message)
  const decide = useMutation({ mutationFn: (approve: boolean) => returnActions.decide(scope, v.ret.id, { approve, note: note.trim() || undefined }), onSuccess: ok, onError: err })
  const recv = useMutation({ mutationFn: () => returnActions.received(scope, v.ret.id), onSuccess: ok, onError: err })
  const insp = useMutation({ mutationFn: (accept: boolean) => returnActions.inspect(scope, v.ret.id, { accept, restock, note: note.trim() || undefined }), onSuccess: ok, onError: err })
  const s = v.ret.status
  if (!['REQUESTED', 'APPROVED', 'RECEIVED'].includes(s)) return null
  return (
    <div className="space-y-2 rounded-lg bg-slate-50 p-3">
      {s !== 'APPROVED' && <TextField label={s === 'REQUESTED' ? 'Note to the customer (required to reject)' : 'Inspection note (required if it fails)'} value={note} onChange={(e) => setNote(e.target.value)} maxLength={300} />}
      {s === 'REQUESTED' && <div className="flex gap-2"><Button loading={decide.isPending} onClick={() => decide.mutate(true)}>Approve return</Button><Button variant="danger" disabled={note.trim().length < 3} onClick={() => decide.mutate(false)}>Reject</Button></div>}
      {s === 'APPROVED' && <Button loading={recv.isPending} onClick={() => recv.mutate()}>Mark goods received</Button>}
      {s === 'RECEIVED' && <><label className="flex items-center gap-2 text-sm"><input type="checkbox" checked={restock} onChange={(e) => setRestock(e.target.checked)} />Put the goods back on sale</label>
        <div className="flex gap-2"><Button loading={insp.isPending && insp.variables === true} onClick={() => insp.mutate(true)}>Accept and refund {inr(v.ret.refundAmount)}</Button><Button variant="danger" disabled={note.trim().length < 3} onClick={() => insp.mutate(false)}>Fail inspection</Button></div></>}
    </div>
  )
}

export function ReturnsQueuePage({ scope }: { scope: 'seller' | 'admin' }) {
  const base = scope === 'seller' ? '/seller' : portalBase(useLocation().pathname); const nav = useNavigate()
  const [status, setStatus] = useState(''); const [page, setPage] = useState(0)
  const stats = useQuery({ queryKey: ['return-stats'], queryFn: returnActions.stats, enabled: scope === 'admin' })
  const list = useQuery({ queryKey: ['returns', scope, status, page], queryFn: () => returnsApi(scope).list({ status: scope === 'admin' ? status : undefined, page, size: 12 }), placeholderData: (p) => p })
  return (
    <div className="space-y-4"><div><h1 className="text-2xl font-bold text-slate-900">Returns</h1><p className="text-sm text-slate-500">{scope === 'seller' ? 'Review return requests for your products.' : 'Monitor and handle returns across the marketplace.'}</p></div>
      {scope === 'admin' && <div className="grid gap-3 sm:grid-cols-5">{[['requested', 'Requested'], ['approved', 'Approved'], ['received', 'Received'], ['refunded', 'Refunded'], ['refundsFailed', 'Failed refunds']].map(([k, l]) => <Card key={k}><p className="text-3xl font-bold">{stats.data?.[k] ?? '-'}</p><p className="text-xs text-slate-500">{l}</p></Card>)}</div>}
      <Card>
        {scope === 'admin' && <div className="mb-4 w-64"><SelectField label="Status" value={status} onChange={(e) => { setStatus(e.target.value); setPage(0) }}><option value="">All</option>{['REQUESTED', 'APPROVED', 'RECEIVED', 'REFUND_PENDING', 'REFUNDED', 'REJECTED', 'CLOSED', 'CANCELLED'].map((s) => <option key={s} value={s}>{label(s)}</option>)}</SelectField></div>}
        {list.error && <Alert>{toApiError(list.error).message}</Alert>}
        <DataTable loading={list.isLoading} rows={list.data?.items} rowKey={(r) => r.id} empty="No returns."
          columns={[{ header: 'Order', cell: (r) => r.orderNumber }, { header: 'Reason', cell: (r) => REASONS.find((x) => x[0] === r.reason)?.[1] ?? r.reason }, { header: 'Requested', cell: (r) => new Date(r.createdAt).toLocaleDateString() }, { header: 'Value', cell: (r) => inr(r.refundAmount) }, { header: 'Status', cell: (r) => <Badge tone={tone(r.status)}>{label(r.status)}</Badge> },
            { header: '', cell: (r) => <Button variant="secondary" aria-label={`Open return for ${r.orderNumber}`} onClick={() => nav(`${base}/returns/${r.id}`)}>Open</Button> }]} />
        {list.data && <Pagination page={page} size={12} total={list.data.total} onPage={setPage} />}</Card></div>
  )
}

export function ReturnWorkPage({ scope }: { scope: 'seller' | 'admin' }) {
  const { id = '' } = useParams(); const base = scope === 'seller' ? '/seller' : portalBase(useLocation().pathname); const qc = useQueryClient()
  const q = useQuery({ queryKey: ['return', scope, id], queryFn: () => returnsApi(scope).one(id) })
  if (q.isLoading) return <Spinner />; if (q.error || !q.data) return <Alert>{toApiError(q.error).message}</Alert>
  return <div className="space-y-4"><Link to={`${base}/returns`} className="text-sm text-indigo-600 hover:underline">← All returns</Link><h1 className="text-2xl font-bold text-slate-900">Return for order {q.data.ret.orderNumber}</h1>
    <Card><Detail v={q.data} /></Card><ReturnPickupCard returnId={id} returnStatus={q.data.ret.status} scope={scope} /><Actions scope={scope} v={q.data} onDone={(v) => { qc.setQueryData(['return', scope, id], v); qc.invalidateQueries({ queryKey: ['returns'] }); qc.invalidateQueries({ queryKey: ['return-stats'] }) }} /></div>
}

export function RefundsPage() {
  const qc = useQueryClient(); const toast = useToast(); const [page, setPage] = useState(0); const list = useQuery({ queryKey: ['refunds', page], queryFn: () => returnActions.refunds(page), placeholderData: (p) => p })
  const retry = useMutation({ mutationFn: (id: string) => returnActions.retryRefund(id), onSuccess: (v) => { qc.invalidateQueries({ queryKey: ['refunds'] }); toast(v.refund?.status === 'COMPLETED' ? 'success' : 'error', v.refund?.status === 'COMPLETED' ? 'Refund completed' : `Refund still failing: ${v.refund?.failureReason ?? ''}`) }, onError: (e) => toast('error', toApiError(e).message) })
  return (
    <div className="space-y-4"><div><h1 className="text-2xl font-bold text-slate-900">Refunds</h1><p className="text-sm text-slate-500">Every refund issued for returns, with retry for failures.</p></div>
      <Card>{list.error && <Alert>{toApiError(list.error).message}</Alert>}
        <DataTable loading={list.isLoading} rows={list.data?.items} rowKey={(r) => r.id} empty="No refunds yet."
          columns={[{ header: 'Created', cell: (r) => new Date(r.createdAt).toLocaleString() }, { header: 'Amount', cell: (r) => inr(r.amount) }, { header: 'Status', cell: (r) => <Badge tone={r.status === 'COMPLETED' ? 'green' : r.status === 'FAILED' ? 'red' : 'amber'}>{label(r.status)}</Badge> }, { header: 'Attempts', cell: (r) => r.attempts }, { header: 'Detail', cell: (r) => r.failureReason ?? r.paymentRef ?? '-' },
            { header: '', cell: (r) => r.status === 'FAILED' && <Button variant="secondary" aria-label="Retry refund" loading={retry.isPending && retry.variables === r.id} onClick={() => retry.mutate(r.id)}>Retry</Button> }]} />
        {list.data && <Pagination page={page} size={15} total={list.data.total} onPage={setPage} />}</Card></div>
  )
}
