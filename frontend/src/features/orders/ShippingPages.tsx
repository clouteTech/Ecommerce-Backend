import { ShippingLabelCard } from './FulfilmentExtras'
import { useState } from 'react'
import { useLocation, useNavigate, useParams, Link } from 'react-router-dom'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import StoreLayout from '../../layouts/StoreLayout'
import { shippingApi, type ShipmentView } from '../../services/fulfilmentApi'
import { orderApi } from '../../services/orderApi'
import { toApiError } from '../../services/apiClient'
import { Alert, Badge, Button, Card, SelectField, Spinner, TextField } from '../../components/ui'
import { Modal, useToast } from '../../components/feedback'
import { DataTable, Pagination } from '../../components/Table'
import { label } from '../store/OrderPages'
import { portalBase } from '../admin/SellersPage'

const tone = (s: string) => (s === 'DELIVERED' ? 'green' : s === 'FAILED_ATTEMPT' || s === 'RETURNED_TO_SELLER' ? 'red' : 'amber') as 'green' | 'red' | 'amber'

export function TrackingTimeline({ events }: { events: { status: string; note: string; location?: string | null; at?: string; createdAt?: string }[] }) {
  return <ol className="space-y-3 text-sm">{events.map((e, i) => <li key={i} className="border-l-2 border-indigo-200 pl-3"><div className="font-medium">{label(e.status)}</div><div className="text-slate-600">{e.note}{e.location ? ` · ${e.location}` : ''}</div><div className="text-xs text-slate-400">{new Date((e.at ?? e.createdAt)!).toLocaleString()}</div></li>)}</ol>
}

/** Public: guests can follow a parcel with just its tracking number. */
export function TrackPage() {
  const [n, setN] = useState(new URLSearchParams(window.location.search).get('n') ?? ''); const [q, setQ] = useState(n)
  const t = useQuery({ queryKey: ['track', q], queryFn: () => shippingApi.track(q), enabled: !!q, retry: false })
  return (
    <StoreLayout>
      <h1 className="mb-4 text-2xl font-bold text-slate-900">Track your parcel</h1>
      <form className="mb-4 flex max-w-lg gap-2" onSubmit={(e) => { e.preventDefault(); setQ(n.trim()) }}><div className="flex-1"><TextField label="Tracking number" value={n} onChange={(e) => setN(e.target.value)} /></div><Button type="submit" className="self-end" disabled={n.trim().length < 5}>Track</Button></form>
      {t.isLoading && <Spinner />}{t.error && <Alert>{toApiError(t.error).message}</Alert>}
      {t.data && <Card title={`${t.data.trackingNumber} · ${t.data.carrier}`}><div className="mb-3 flex gap-3 text-sm"><Badge tone={tone(t.data.status)}>{label(t.data.status)}</Badge>{t.data.estimatedDelivery && <span className="text-slate-600">Estimated delivery {new Date(t.data.estimatedDelivery).toLocaleDateString()}</span>}</div><TrackingTimeline events={t.data.events} /></Card>}
    </StoreLayout>
  )
}

export function ShipmentsForOrder({ orderId }: { orderId: string }) {
  const q = useQuery({ queryKey: ['order-shipments', orderId], queryFn: () => shippingApi.forOrder(orderId), retry: false })
  if (!q.data || q.data.length === 0) return null
  return <Card title="Shipment tracking">{q.data.map((s) => <div key={s.shipment.id} className="mb-4"><div className="mb-2 flex flex-wrap items-center gap-2 text-sm"><span className="font-mono">{s.shipment.trackingNumber}</span><span className="text-slate-500">{s.shipment.carrier}</span><Badge tone={tone(s.shipment.status)}>{label(s.shipment.status)}</Badge>{s.shipment.estimatedDelivery && <span className="text-xs text-slate-500">ETA {new Date(s.shipment.estimatedDelivery).toLocaleDateString()}</span>}</div><TrackingTimeline events={s.events} /></div>)}</Card>
}

// ---------------- seller ----------------
const NEXT: Record<string, string[]> = { CREATED: ['PICKED_UP'], PICKED_UP: ['IN_TRANSIT'], IN_TRANSIT: ['OUT_FOR_DELIVERY'], OUT_FOR_DELIVERY: ['DELIVERED', 'FAILED_ATTEMPT'], FAILED_ATTEMPT: ['OUT_FOR_DELIVERY'] }

function ShipmentModal({ id, onClose }: { id: string; onClose: () => void }) {
  const qc = useQueryClient(); const toast = useToast(); const q = useQuery({ queryKey: ['seller-shipment', id], queryFn: () => shippingApi.sellerOne(id) })
  const [loc, setLoc] = useState(''); const [note, setNote] = useState('')
  const ev = useMutation({ mutationFn: (status: string) => shippingApi.event(id, { status, location: loc || undefined, note: note || undefined }), onSuccess: (v: ShipmentView) => { qc.setQueryData(['seller-shipment', id], v); qc.invalidateQueries({ queryKey: ['seller-shipments'] }); qc.invalidateQueries({ queryKey: ['seller-orders'] }); setNote(''); toast('success', `Shipment is now ${label(v.shipment.status)}`) }, onError: (e) => toast('error', toApiError(e).message) })
  const s = q.data
  return (
    <Modal title={s ? `Shipment ${s.shipment.trackingNumber}` : 'Shipment'} onClose={onClose} wide>
      {!s ? <Spinner /> : <div className="space-y-3 text-sm">
        <div className="flex flex-wrap items-center gap-2"><Badge tone={tone(s.shipment.status)}>{label(s.shipment.status)}</Badge><span>{s.shipment.carrier} · order {s.shipment.orderNumber}</span></div>
        <ul className="rounded-lg border divide-y">{s.items.map((i) => <li key={i.id} className="flex justify-between p-2"><span>{i.title}</span><span>× {i.quantity}</span></li>)}</ul>
        <ShippingLabelCard shipmentId={id} shipmentStatus={s.shipment.status} />
        <TrackingTimeline events={s.events} />
        {(NEXT[s.shipment.status] ?? []).length > 0 && (<div className="space-y-2 rounded-lg bg-slate-50 p-3"><div className="grid gap-2 sm:grid-cols-2"><TextField label="Location (optional)" value={loc} onChange={(e) => setLoc(e.target.value)} /><TextField label="Note (optional)" value={note} onChange={(e) => setNote(e.target.value)} /></div>
          <div className="flex flex-wrap gap-2">{NEXT[s.shipment.status].map((n) => <Button key={n} variant={n === 'FAILED_ATTEMPT' ? 'danger' : 'primary'} loading={ev.isPending && ev.variables === n} onClick={() => ev.mutate(n)}>{n === 'DELIVERED' ? 'Confirm delivery' : `Mark ${label(n).toLowerCase()}`}</Button>)}</div>
          <p className="text-xs text-slate-500">In this environment you act as the carrier's hand-off. A carrier integration would send the same events automatically.</p></div>)}
      </div>}
    </Modal>
  )
}

export function SellerShipmentsPage() {
  const qc = useQueryClient(); const toast = useToast(); const [page, setPage] = useState(0); const [open, setOpen] = useState<string | null>(null); const [creating, setCreating] = useState<{ fid: string; order: string } | null>(null); const [carrier, setCarrier] = useState('')
  const list = useQuery({ queryKey: ['seller-shipments', page], queryFn: () => shippingApi.sellerList(page), placeholderData: (p) => p })
  const packed = useQuery({ queryKey: ['seller-orders', 'PACKED', 0], queryFn: () => orderApi.sellerList({ status: 'PACKED', page: 0, size: 20 }) })
  const carriers = useQuery({ queryKey: ['carriers'], queryFn: shippingApi.carriers })
  const create = useMutation({ mutationFn: () => shippingApi.create(creating!.fid, carrier || carriers.data![0].code), onSuccess: (v) => { qc.invalidateQueries({ queryKey: ['seller-shipments'] }); qc.invalidateQueries({ queryKey: ['seller-orders'] }); toast('success', `Shipment ${v.shipment.trackingNumber} created`); setCreating(null); setOpen(v.shipment.id) } })
  return (
    <div className="space-y-4">
      <div><h1 className="text-2xl font-bold text-slate-900">Shipments</h1><p className="text-sm text-slate-500">Hand packed orders to a carrier and follow them to delivery.</p></div>
      <Card title="Ready to ship">{packed.isLoading ? <Spinner /> : packed.data?.items.length === 0 ? <p className="text-sm text-slate-500">No packed orders waiting. Mark orders as packed on the Orders page first.</p> : (
        <ul className="divide-y text-sm">{packed.data?.items.map((o) => <li key={o.fulfilment.id} className="flex items-center justify-between py-2"><span className="font-mono text-xs">{o.orderNumber}</span><span>{o.items.length} item(s)</span><Button aria-label={`Create shipment for ${o.orderNumber}`} onClick={() => setCreating({ fid: o.fulfilment.id, order: o.orderNumber })}>Create shipment</Button></li>)}</ul>)}</Card>
      <Card title="All shipments">
        {list.error && <Alert>{toApiError(list.error).message}</Alert>}
        <DataTable loading={list.isLoading} rows={list.data?.items} rowKey={(s) => s.id} empty="No shipments yet."
          columns={[{ header: 'Tracking', cell: (s) => <span className="font-mono text-xs">{s.trackingNumber}</span> }, { header: 'Order', cell: (s) => s.orderNumber }, { header: 'Carrier', cell: (s) => s.carrier }, { header: 'Status', cell: (s) => <Badge tone={tone(s.status)}>{label(s.status)}</Badge> },
            { header: 'ETA', cell: (s) => s.estimatedDelivery ? new Date(s.estimatedDelivery).toLocaleDateString() : '-' }, { header: '', cell: (s) => <Button variant="secondary" aria-label={`Open shipment ${s.trackingNumber}`} onClick={() => setOpen(s.id)}>Open</Button> }]} />
        {list.data && <Pagination page={page} size={10} total={list.data.total} onPage={setPage} />}
      </Card>
      {creating && <Modal title={`Create shipment for ${creating.order}`} onClose={() => setCreating(null)}><div className="space-y-4">{create.error && <Alert>{toApiError(create.error).message}</Alert>}
        <SelectField label="Carrier" value={carrier || carriers.data?.[0]?.code || ''} onChange={(e) => setCarrier(e.target.value)}>{carriers.data?.map((c) => <option key={c.code} value={c.code}>{c.name} (about {c.estDays} days)</option>)}</SelectField>
        <div className="flex justify-end gap-2"><Button variant="secondary" onClick={() => setCreating(null)}>Cancel</Button><Button loading={create.isPending} onClick={() => create.mutate()}>Create shipment</Button></div></div></Modal>}
      {open && <ShipmentModal id={open} onClose={() => setOpen(null)} />}
    </div>
  )
}

// ---------------- admin ----------------
export function AdminShipmentsPage() {
  const nav = useNavigate(); const base = portalBase(useLocation().pathname); const qc = useQueryClient(); const toast = useToast()
  const [q, setQ] = useState(''); const [status, setStatus] = useState(''); const [page, setPage] = useState(0); const [adding, setAdding] = useState(false)
  const stats = useQuery({ queryKey: ['ship-stats'], queryFn: shippingApi.adminStats }); const carriers = useQuery({ queryKey: ['admin-carriers'], queryFn: shippingApi.adminCarriers })
  const list = useQuery({ queryKey: ['admin-shipments', q, status, page], queryFn: () => shippingApi.adminList({ q, status, page, size: 12 }), placeholderData: (p) => p })
  const toggle = useMutation({ mutationFn: (c: { id: string; active: boolean }) => shippingApi.updateCarrier(c.id, { active: !c.active }), onSuccess: () => { qc.invalidateQueries({ queryKey: ['admin-carriers'] }); qc.invalidateQueries({ queryKey: ['carriers'] }) }, onError: (e) => toast('error', toApiError(e).message) })
  const [f, setF] = useState({ code: '', name: '', trackingPrefix: '', estDays: '4' })
  const add = useMutation({ mutationFn: () => shippingApi.createCarrier({ ...f, estDays: Number(f.estDays) }), onSuccess: () => { qc.invalidateQueries({ queryKey: ['admin-carriers'] }); toast('success', 'Carrier added'); setAdding(false); setF({ code: '', name: '', trackingPrefix: '', estDays: '4' }) } })
  const tiles: [string, string][] = [['created', 'Created'], ['in_transit', 'In transit'], ['out_for_delivery', 'Out for delivery'], ['delivered', 'Delivered'], ['failed_attempt', 'Failed attempts']]
  return (
    <div className="space-y-4">
      <div><h1 className="text-2xl font-bold text-slate-900">Shipments</h1><p className="text-sm text-slate-500">Monitor deliveries and manage carriers.</p></div>
      <div className="grid gap-3 sm:grid-cols-5">{tiles.map(([k, l]) => <Card key={k}><p className="text-3xl font-bold">{stats.data?.[k] ?? '-'}</p><p className="text-xs text-slate-500">{l}</p></Card>)}</div>
      <Card>
        <div className="mb-4 grid gap-3 sm:grid-cols-2"><TextField label="Tracking or order number" value={q} onChange={(e) => { setQ(e.target.value); setPage(0) }} /><SelectField label="Status" value={status} onChange={(e) => { setStatus(e.target.value); setPage(0) }}><option value="">All</option>{['CREATED', 'PICKED_UP', 'IN_TRANSIT', 'OUT_FOR_DELIVERY', 'DELIVERED', 'FAILED_ATTEMPT', 'RETURNED_TO_SELLER'].map((s) => <option key={s} value={s}>{label(s)}</option>)}</SelectField></div>
        {list.error && <Alert>{toApiError(list.error).message}</Alert>}
        <DataTable loading={list.isLoading} rows={list.data?.items} rowKey={(s) => s.id} empty="No shipments match your filters."
          columns={[{ header: 'Tracking', cell: (s) => <span className="font-mono text-xs">{s.trackingNumber}</span> }, { header: 'Order', cell: (s) => s.orderNumber }, { header: 'Carrier', cell: (s) => s.carrier }, { header: 'Status', cell: (s) => <Badge tone={tone(s.status)}>{label(s.status)}</Badge> }, { header: 'Created', cell: (s) => new Date(s.createdAt).toLocaleDateString() },
            { header: '', cell: (s) => <Button variant="secondary" aria-label={`View shipment ${s.trackingNumber}`} onClick={() => nav(`${base}/shipments/${s.id}`)}>View</Button> }]} />
        {list.data && <Pagination page={page} size={12} total={list.data.total} onPage={setPage} />}
      </Card>
      <Card title="Carriers"><ul className="divide-y text-sm">{carriers.data?.map((c) => <li key={c.id} className="flex items-center justify-between py-2"><span><b>{c.name}</b> <span className="font-mono text-xs text-slate-400">{c.code} · {c.trackingPrefix}</span> · ~{c.estDays} days</span><Button variant={c.active ? 'danger' : 'secondary'} aria-label={`${c.active ? 'Deactivate' : 'Activate'} ${c.name}`} onClick={() => toggle.mutate(c)}>{c.active ? 'Deactivate' : 'Activate'}</Button></li>)}</ul><div className="mt-3"><Button variant="secondary" onClick={() => setAdding(true)}>Add carrier</Button></div></Card>
      {adding && <Modal title="Add carrier" onClose={() => setAdding(false)}><form className="space-y-3" onSubmit={(e) => { e.preventDefault(); add.mutate() }}>{add.error && <Alert>{toApiError(add.error).message}</Alert>}
        <TextField label="Code" value={f.code} onChange={(e) => setF({ ...f, code: e.target.value })} /><TextField label="Name" value={f.name} onChange={(e) => setF({ ...f, name: e.target.value })} /><TextField label="Tracking prefix (2-6 letters)" value={f.trackingPrefix} onChange={(e) => setF({ ...f, trackingPrefix: e.target.value })} /><TextField label="Typical days to deliver" inputMode="numeric" value={f.estDays} onChange={(e) => setF({ ...f, estDays: e.target.value.replace(/\D/g, '') })} />
        <div className="flex justify-end gap-2"><Button variant="secondary" type="button" onClick={() => setAdding(false)}>Cancel</Button><Button type="submit" loading={add.isPending} disabled={f.code.length < 2 || f.name.length < 2 || !/^[A-Za-z]{2,6}$/.test(f.trackingPrefix)}>Add carrier</Button></div></form></Modal>}
    </div>
  )
}

export function AdminShipmentPage() {
  const { id = '' } = useParams(); const base = portalBase(useLocation().pathname); const q = useQuery({ queryKey: ['admin-shipment', id], queryFn: () => shippingApi.adminOne(id) })
  if (q.isLoading) return <Spinner />; if (q.error || !q.data) return <Alert>{toApiError(q.error).message}</Alert>
  const s = q.data
  return (
    <div className="space-y-4"><div><Link to={`${base}/shipments`} className="text-sm text-indigo-600 hover:underline">← All shipments</Link><h1 className="text-2xl font-bold text-slate-900">Shipment {s.shipment.trackingNumber}</h1></div>
      <div className="grid gap-4 md:grid-cols-2"><Card title="Details"><dl className="space-y-1 text-sm"><div className="flex justify-between"><dt>Status</dt><dd><Badge tone={tone(s.shipment.status)}>{label(s.shipment.status)}</Badge></dd></div><div className="flex justify-between"><dt>Order</dt><dd>{s.shipment.orderNumber}</dd></div><div className="flex justify-between"><dt>Carrier</dt><dd>{s.shipment.carrier}</dd></div><div className="flex justify-between"><dt>Shipping fee paid</dt><dd>₹{s.shipment.shippingCost}</dd></div></dl>
        <ul className="mt-3 text-sm">{s.items.map((i) => <li key={i.id}>{i.title} × {i.quantity}</li>)}</ul></Card>
        <Card title="Delivery attempts">{s.attempts.length === 0 ? <p className="text-sm text-slate-500">None yet.</p> : <ul className="text-sm">{s.attempts.map((a) => <li key={a.id}>#{a.attemptNo} {a.outcome.toLowerCase()} {a.note ? `· ${a.note}` : ''}</li>)}</ul>}</Card></div>
      <Card title="Tracking history"><TrackingTimeline events={s.events} /></Card></div>
  )
}
