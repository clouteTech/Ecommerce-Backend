import { useState } from 'react'
import { Link, useLocation, useNavigate, useParams } from 'react-router-dom'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { Chart } from '../../components/Chart'
import { orderApi, type SellerOrder } from '../../services/orderApi'
import { inr } from '../../services/catalogApi'
import { toApiError } from '../../services/apiClient'
import { Alert, Badge, Button, Card, SelectField, Spinner, TextField } from '../../components/ui'
import { Modal, useToast } from '../../components/feedback'
import { DataTable, Pagination } from '../../components/Table'
import { OrderDetails, OrderTimeline, label, orderTone } from '../store/OrderPages'
import { portalBase } from '../admin/SellersPage'

// ---------------- seller ----------------
export function SellerOrdersPage() {
  const qc = useQueryClient(); const toast = useToast(); const [status, setStatus] = useState(''); const [page, setPage] = useState(0); const [open, setOpen] = useState<SellerOrder | null>(null)
  const stats = useQuery({ queryKey: ['seller-order-stats'], queryFn: orderApi.sellerStats })
  const list = useQuery({ queryKey: ['seller-orders', status, page], queryFn: () => orderApi.sellerList({ status, page, size: 10 }), placeholderData: (p) => p })
  const adv = useMutation({ mutationFn: (v: { id: string; s: 'PROCESSING' | 'PACKED' }) => orderApi.sellerAdvance(v.id, v.s),
    onSuccess: (o) => { qc.invalidateQueries({ queryKey: ['seller-orders'] }); qc.invalidateQueries({ queryKey: ['seller-order-stats'] }); toast('success', `${o.orderNumber} is now ${label(o.fulfilment.status)}`); setOpen(o) }, onError: (e) => toast('error', toApiError(e).message) })
  const tiles: [string, string][] = [['pending', 'To accept'], ['processing', 'Processing'], ['packed', 'Packed'], ['shipped', 'Shipped'], ['delivered', 'Delivered']]
  const next = (s: string): 'PROCESSING' | 'PACKED' | null => (s === 'PENDING' ? 'PROCESSING' : s === 'PROCESSING' ? 'PACKED' : null)
  return (
    <div className="space-y-4">
      <div><h1 className="text-2xl font-bold text-slate-900">Orders</h1><p className="text-sm text-slate-500">Accept, pack and hand over the orders customers placed with you.</p></div>
      <div className="grid gap-3 sm:grid-cols-5">{tiles.map(([k, l]) => <Card key={k}><p className="text-3xl font-bold">{stats.data?.[k] ?? '-'}</p><p className="text-xs text-slate-500">{l}</p></Card>)}</div>
      <Card>
        <div className="mb-4 w-64"><SelectField label="Status" value={status} onChange={(e) => { setStatus(e.target.value); setPage(0) }}><option value="">All</option>{['PENDING', 'PROCESSING', 'PACKED', 'SHIPPED', 'DELIVERED', 'CANCELLED'].map((s) => <option key={s} value={s}>{label(s)}</option>)}</SelectField></div>
        {list.error && <Alert>{toApiError(list.error).message}</Alert>}
        <DataTable loading={list.isLoading} rows={list.data?.items} rowKey={(o) => o.fulfilment.id} empty="No orders yet."
          columns={[{ header: 'Order', cell: (o) => <span className="font-mono text-xs">{o.orderNumber}</span> }, { header: 'Placed', cell: (o) => new Date(o.orderedAt).toLocaleString() },
            { header: 'Items', cell: (o) => o.items.reduce((n, i) => n + i.quantity, 0) }, { header: 'Value', cell: (o) => inr(o.fulfilment.subtotal) },
            { header: 'Payment', cell: (o) => <Badge tone={orderTone(o.paymentStatus)}>{o.paymentStatus === 'COD_DUE' ? 'Cash on delivery' : label(o.paymentStatus)}</Badge> },
            { header: 'Status', cell: (o) => <Badge tone={orderTone(o.fulfilment.status)}>{label(o.fulfilment.status)}</Badge> },
            { header: '', cell: (o) => <Button variant="secondary" aria-label={`Open order ${o.orderNumber}`} onClick={() => setOpen(o)}>Open</Button> }]} />
        {list.data && <Pagination page={page} size={10} total={list.data.total} onPage={setPage} />}
      </Card>
      {open && (
        <Modal title={`Order ${open.orderNumber}`} onClose={() => setOpen(null)} wide>
          <div className="space-y-3 text-sm">
            <div className="flex items-center gap-2"><Badge tone={orderTone(open.fulfilment.status)}>{label(open.fulfilment.status)}</Badge><span className="text-slate-500">Order status: {label(open.orderStatus)}</span></div>
            <ul className="divide-y rounded-lg border">{open.items.map((i) => <li key={i.id} className="flex justify-between p-2"><span>{i.title} × {i.quantity}<br /><span className="font-mono text-xs text-slate-400">{i.sku}</span></span><span>{inr(i.lineTotal)}</span></li>)}</ul>
            {open.address && <p><b>Ship to:</b> {open.address.recipientName}, {open.address.phone}<br />{open.address.line1}{open.address.line2 ? `, ${open.address.line2}` : ''}, {open.address.city}, {open.address.state} {open.address.postalCode}</p>}
            {open.paymentStatus === 'COD_DUE' && <Alert kind="info">Cash on delivery: collect {inr(open.fulfilment.subtotal + open.fulfilment.shippingFee)} from the customer.</Alert>}
            <div className="flex justify-end gap-2"><Button variant="secondary" onClick={() => setOpen(null)}>Close</Button>
              {next(open.fulfilment.status) && !['CANCELLED'].includes(open.orderStatus) && <Button loading={adv.isPending} onClick={() => adv.mutate({ id: open.fulfilment.id, s: next(open.fulfilment.status)! })}>{open.fulfilment.status === 'PENDING' ? 'Accept order' : 'Mark as packed'}</Button>}</div>
            {open.fulfilment.status === 'PACKED' && <p className="text-xs text-slate-500">Create the shipment from the Shipments page to hand it to the carrier.</p>}
          </div>
        </Modal>)}
    </div>
  )
}

// ---------------- admin / super admin ----------------
export function AdminOrdersPage() {
  const nav = useNavigate(); const base = portalBase(useLocation().pathname); const [q, setQ] = useState(''); const [status, setStatus] = useState(''); const [page, setPage] = useState(0)
  const an = useQuery({ queryKey: ['order-analytics'], queryFn: orderApi.analytics })
  const list = useQuery({ queryKey: ['admin-orders', q, status, page], queryFn: () => orderApi.adminList({ q, status, page, size: 15 }), placeholderData: (p) => p })
  const daily = an.data?.daily ?? []
  const data = { labels: daily.map((d) => d.date.slice(5)), datasets: [{ type: 'bar' as const, label: 'Revenue (₹)', data: daily.map((d) => d.revenue), backgroundColor: '#818cf8', yAxisID: 'y' }, { type: 'line' as const, label: 'Orders', data: daily.map((d) => d.orders), borderColor: '#16a34a', yAxisID: 'y1' }] }
  const options = { maintainAspectRatio: false, plugins: { legend: { position: 'bottom' as const } }, scales: { y: { beginAtZero: true, position: 'left' as const }, y1: { beginAtZero: true, position: 'right' as const, grid: { drawOnChartArea: false } } } }
  return (
    <div className="space-y-4">
      <div><h1 className="text-2xl font-bold text-slate-900">Orders</h1><p className="text-sm text-slate-500">Platform-wide order monitoring (read-only).</p></div>
      <div className="grid gap-3 sm:grid-cols-4">
        <Card><p className="text-3xl font-bold">{an.data?.orders ?? '-'}</p><p className="text-xs text-slate-500">Orders</p></Card><Card><p className="text-3xl font-bold">{an.data ? inr(an.data.revenue) : '-'}</p><p className="text-xs text-slate-500">Revenue (confirmed)</p></Card>
        <Card><p className="text-3xl font-bold">{an.data?.byStatus.confirmed ?? '-'}</p><p className="text-xs text-slate-500">Awaiting fulfilment</p></Card><Card><p className="text-3xl font-bold">{an.data?.byStatus.cancelled ?? '-'}</p><p className="text-xs text-slate-500">Cancelled</p></Card></div>
      <Card title="Last 30 days">{an.isLoading ? <Spinner /> : daily.length === 0 ? <p className="text-sm text-slate-500">No confirmed orders in the last 30 days.</p> : <div className="h-64"><Chart type="bar" data={data} options={options} style={{ height: '100%' }} /></div>}</Card>
      <Card>
        <div className="mb-4 grid gap-3 sm:grid-cols-2"><TextField label="Order number" value={q} onChange={(e) => { setQ(e.target.value); setPage(0) }} />
          <SelectField label="Status" value={status} onChange={(e) => { setStatus(e.target.value); setPage(0) }}><option value="">All</option>{['PENDING_PAYMENT', 'CONFIRMED', 'PROCESSING', 'SHIPPED', 'DELIVERED', 'CANCELLED', 'RETURNED'].map((s) => <option key={s} value={s}>{label(s)}</option>)}</SelectField></div>
        {list.error && <Alert>{toApiError(list.error).message}</Alert>}
        <DataTable loading={list.isLoading} rows={list.data?.items} rowKey={(o) => o.id} empty="No orders match your filters."
          columns={[{ header: 'Order', cell: (o) => <span className="font-mono text-xs">{o.orderNumber}</span> }, { header: 'Placed', cell: (o) => new Date(o.createdAt).toLocaleString() }, { header: 'Total', cell: (o) => inr(o.total) },
            { header: 'Payment', cell: (o) => <Badge tone={orderTone(o.paymentStatus)}>{label(o.paymentStatus)}</Badge> }, { header: 'Status', cell: (o) => <Badge tone={orderTone(o.status)}>{label(o.status)}</Badge> },
            { header: '', cell: (o) => <Button variant="secondary" aria-label={`View order ${o.orderNumber}`} onClick={() => nav(`${base}/orders/${o.id}`)}>View</Button> }]} />
        {list.data && <Pagination page={page} size={15} total={list.data.total} onPage={setPage} />}
      </Card>
    </div>
  )
}

export function AdminOrderPage() {
  const { id = '' } = useParams(); const base = portalBase(useLocation().pathname); const q = useQuery({ queryKey: ['admin-order', id], queryFn: () => orderApi.adminOne(id) })
  if (q.isLoading) return <Spinner />
  if (q.error || !q.data) return <Alert>{toApiError(q.error).message}</Alert>
  const o = q.data.order
  return (
    <div className="space-y-4">
      <div><Link to={`${base}/orders`} className="text-sm text-indigo-600 hover:underline">← All orders</Link><div className="flex flex-wrap items-center justify-between gap-2"><h1 className="text-2xl font-bold text-slate-900">Order {o.orderNumber}</h1><div className="flex gap-2"><Badge tone={orderTone(o.status)}>{label(o.status)}</Badge><Badge tone={orderTone(o.paymentStatus)}>{label(o.paymentStatus)}</Badge></div></div></div>
      {o.cancelReason && <Alert>Cancelled: {o.cancelReason}</Alert>}
      <OrderDetails v={q.data} /><Card title="History"><OrderTimeline v={q.data} /></Card>
    </div>
  )
}
