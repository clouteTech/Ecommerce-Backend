import { useState } from 'react'
import { Link, useNavigate, useParams } from 'react-router-dom'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import StoreLayout from '../../layouts/StoreLayout'
import { Alert, Badge, Button, Card, Spinner, TextField } from '../../components/ui'
import { Modal, useToast } from '../../components/feedback'
import { Pagination } from '../../components/Table'
import { cartApi } from '../../services/cartApi'
import { orderApi, type OrderView } from '../../services/orderApi'
import { inr } from '../../services/catalogApi'
import { toApiError } from '../../services/apiClient'
import { Summary } from './CartPages'
import { ShipmentsForOrder } from '../orders/ShippingPages'
import { ReturnRequestModal } from '../orders/ReturnPages'
import { OrderDeliveryDetails, PromisedDelivery } from '../delivery/DeliveryEstimate'

export const orderTone = (s: string) => (s === 'DELIVERED' || s === 'CONFIRMED' || s === 'PAID' ? 'green' : s === 'CANCELLED' || s === 'FAILED' ? 'red' : s === 'PENDING_PAYMENT' || s === 'PENDING' || s === 'PROCESSING' || s === 'COD_DUE' ? 'amber' : 'indigo') as 'green' | 'red' | 'amber' | 'indigo'
export const label = (s: string) => s.replace(/_/g, ' ').toLowerCase().replace(/^\w/, (c) => c.toUpperCase())

/** Step 3 of checkout: choose how to pay, place the order, and (for online payments) pay through the test gateway. */
export function PaymentPage() {
  const { id = '' } = useParams(); const nav = useNavigate(); const qc = useQueryClient(); const toast = useToast()
  const co = useQuery({ queryKey: ['checkout', id], queryFn: () => cartApi.getCheckout(id), retry: false })
  const [method, setMethod] = useState<'ONLINE' | 'COD'>('ONLINE')
  const [orderId, setOrderId] = useState<string | null>(null)
  const pay = useMutation({ mutationFn: (oid: string) => orderApi.pay(oid) })
  const place = useMutation({
    mutationFn: () => orderApi.create(id, method),
    onSuccess: (o) => { qc.invalidateQueries({ queryKey: ['cart'] }); setOrderId(o.order.id); if (method === 'COD') nav(`/orders/${o.order.id}?placed=1`, { replace: true }); else pay.mutate(o.order.id) },
  })
  const sim = useMutation({ mutationFn: (v: { pid: string; outcome: 'SUCCESS' | 'FAILURE' }) => orderApi.simulate(v.pid, v.outcome), onSuccess: (p) => { if (p.status === 'SUCCESS') { qc.invalidateQueries({ queryKey: ['orders'] }); toast('success', 'Payment received'); nav(`/orders/${p.orderId}?placed=1`, { replace: true }) } else { toast('error', 'The payment failed. You can try again.') } }, onError: (e) => toast('error', toApiError(e).message) })
  const retry = useMutation({ mutationFn: () => orderApi.pay(orderId!), onSuccess: (p) => { pay.reset(); pay.mutate(p.orderId) } })
  const cancel = useMutation({ mutationFn: () => cartApi.cancelCheckout(id), onSuccess: () => { toast('success', 'Checkout cancelled and stock released'); nav('/cart') } })
  if (co.isLoading) return <StoreLayout><Spinner /></StoreLayout>
  if (co.error || !co.data) return <StoreLayout><Alert>{toApiError(co.error).message}</Alert><Link to="/cart" className="mt-3 inline-block text-indigo-600 hover:underline">Back to cart</Link></StoreLayout>
  const k = co.data; const s = k.snapshot; const p = pay.data
  const addr = s.address
  return (
    <StoreLayout>
      <h1 className="mb-4 text-2xl font-bold text-slate-900">Payment</h1>
      {k.status !== 'OPEN' && !orderId && <Alert>This checkout is {k.status.toLowerCase()}. <Link to="/cart" className="underline">Return to your cart</Link></Alert>}
      <div className="grid gap-6 lg:grid-cols-[1fr_22rem]">
        <div className="space-y-4">
          <Card title="Deliver to"><p className="text-sm">{addr.recipientName} · {addr.phone}<br />{addr.line1}{addr.line2 ? `, ${addr.line2}` : ''}, {addr.city}, {addr.state} {addr.postalCode}</p></Card>
          <PromisedDelivery e={s.delivery} titles={Object.fromEntries(s.lines.map((l) => [l.sku, l.productTitle]))} />
          {!orderId ? (
            <Card title="Payment method">
              <div role="radiogroup" aria-label="Payment method" className="space-y-2 text-sm">
                <label className={`flex cursor-pointer gap-3 rounded-lg border p-3 ${method === 'ONLINE' ? 'border-indigo-600 bg-indigo-50' : 'border-slate-200'}`}><input type="radio" name="pm" checked={method === 'ONLINE'} onChange={() => setMethod('ONLINE')} /><span><b>Pay online</b> (test gateway)<br /><span className="text-slate-500">A built-in simulator is used in this environment: no real money moves.</span></span></label>
                <label className={`flex cursor-pointer gap-3 rounded-lg border p-3 ${method === 'COD' ? 'border-indigo-600 bg-indigo-50' : 'border-slate-200'}`}><input type="radio" name="pm" checked={method === 'COD'} onChange={() => setMethod('COD')} /><span><b>Cash on delivery</b><br /><span className="text-slate-500">Pay when the order arrives.</span></span></label>
              </div>
              {place.error && <div className="mt-3"><Alert>{toApiError(place.error).message}</Alert></div>}
              <div className="mt-4 flex gap-2"><Button disabled={k.status !== 'OPEN'} loading={place.isPending} onClick={() => place.mutate()}>{method === 'COD' ? 'Place order' : 'Place order and pay'}</Button><Button variant="secondary" loading={cancel.isPending} disabled={k.status !== 'OPEN'} onClick={() => cancel.mutate()}>Cancel checkout</Button></div>
            </Card>
          ) : (
            <Card title="Complete your payment">
              {pay.error && <Alert>{toApiError(pay.error).message}</Alert>}
              {p && p.status === 'INITIATED' && (
                <div className="space-y-3 text-sm"><Alert kind="info">Test payment gateway (simulated). Attempt {p.attempt}. Amount {inr(p.amount)}.</Alert>
                  <div className="flex flex-wrap gap-2"><Button loading={sim.isPending} onClick={() => sim.mutate({ pid: p.paymentId, outcome: 'SUCCESS' })}>Pay {inr(p.amount)}</Button><Button variant="danger" disabled={sim.isPending} onClick={() => sim.mutate({ pid: p.paymentId, outcome: 'FAILURE' })}>Simulate a failed payment</Button></div></div>)}
              {(p?.status === 'FAILED' || sim.data?.status === 'FAILED') && <div className="space-y-2"><Alert>The payment failed. Your items are still reserved.</Alert><Button loading={retry.isPending} onClick={() => retry.mutate()}>Try again</Button> <Link to={`/orders/${orderId}`} className="ml-2 text-sm text-indigo-600 hover:underline">View order</Link></div>}
              {!p && !pay.error && <Spinner />}
            </Card>)}
        </div>
        <aside><Card title="Order summary"><Summary cart={{ ...s, couponCode: s.couponCode }} /><p className="mt-2 text-xs text-slate-500">Reference {k.orderRef}. Reserved until {new Date(k.expiresAt).toLocaleTimeString()}.</p></Card></aside>
      </div>
    </StoreLayout>
  )
}

export function OrdersPage() {
  const [page, setPage] = useState(0); const list = useQuery({ queryKey: ['orders', page], queryFn: () => orderApi.mine(page), placeholderData: (p) => p })
  return (
    <StoreLayout>
      <h1 className="mb-4 text-2xl font-bold text-slate-900">My orders</h1>
      {list.isLoading ? <Spinner /> : list.error ? <Alert>{toApiError(list.error).message}</Alert> : list.data?.items.length === 0 ? <Card><p className="text-slate-600">You have not placed any orders yet. <Link to="/shop" className="text-indigo-600 hover:underline">Start shopping</Link></p></Card> : (
        <ul className="space-y-3">{list.data?.items.map((o) => (
          <li key={o.id}><Link to={`/orders/${o.id}`} className="flex flex-wrap items-center justify-between gap-2 rounded-xl border border-slate-200 bg-white p-4 hover:border-indigo-400">
            <div><div className="font-semibold">{o.orderNumber}</div><div className="text-xs text-slate-500">{new Date(o.createdAt).toLocaleString()} · {o.paymentMethod === 'COD' ? 'Cash on delivery' : 'Paid online'}</div></div>
            <div className="flex items-center gap-3"><Badge tone={orderTone(o.status)}>{label(o.status)}</Badge><span className="font-bold">{inr(o.total)}</span></div></Link></li>))}</ul>)}
      {list.data && <Pagination page={page} size={8} total={list.data.total} onPage={setPage} />}
    </StoreLayout>
  )
}

export function OrderTimeline({ v }: { v: OrderView }) {
  return <ol className="space-y-3 text-sm">{v.history.map((h) => <li key={h.id} className="border-l-2 border-indigo-200 pl-3"><div className="font-medium">{label(h.toStatus)}</div><div className="text-slate-600">{h.reason}</div><div className="text-xs text-slate-400">{new Date(h.createdAt).toLocaleString()}</div></li>)}</ol>
}

export function OrderDetails({ v }: { v: OrderView }) {
  const o = v.order
  return (
    <div className="grid gap-4 md:grid-cols-2">
      <Card title="Items"><ul className="divide-y text-sm">{v.items.map((i) => <li key={i.id} className="flex justify-between py-2"><span>{i.title} <span className="text-slate-500">× {i.quantity}</span><br /><span className="font-mono text-xs text-slate-400">{i.sku}</span></span><span>{inr(i.lineTotal)}</span></li>)}</ul></Card>
      <Card title="Totals"><dl className="space-y-1 text-sm"><div className="flex justify-between"><dt>Subtotal</dt><dd>{inr(o.subtotal)}</dd></div><div className="flex justify-between text-green-700"><dt>Discounts{o.couponCode ? ` (${o.couponCode})` : ''}</dt><dd>− {inr(o.discountTotal)}</dd></div><div className="flex justify-between"><dt>Shipping</dt><dd>{inr(o.shippingTotal)}</dd></div>
        <div className="flex justify-between border-t pt-1 font-bold"><dt>Total</dt><dd>{inr(o.total)}</dd></div><div className="flex justify-between text-xs text-slate-500"><dt>Includes tax</dt><dd>{inr(o.taxTotal)}</dd></div>{(v.taxBreakdown ?? []).map((b) => <div key={b.taxClass + b.ratePercent} className="flex justify-between pl-3 text-xs text-slate-400" data-testid="tax-line"><dt>{b.taxClass.toLowerCase()} at {Number(b.ratePercent)}% on {inr(b.taxableIncludingTax)}</dt><dd>{inr(b.tax)}</dd></div>)}</dl></Card>
      {v.address && <Card title="Delivery address"><p className="text-sm">{v.address.recipientName} · {v.address.phone}<br />{v.address.line1}{v.address.line2 ? `, ${v.address.line2}` : ''}<br />{v.address.city}, {v.address.state} {v.address.postalCode}</p></Card>}
      <Card title="Shipments">{v.fulfilments.map((f) => <div key={f.fulfilment.id} className="mb-2 text-sm"><Badge tone={orderTone(f.fulfilment.status)}>{label(f.fulfilment.status)}</Badge> <span className="text-slate-600">{f.items.map((i) => `${i.title} × ${i.quantity}`).join(', ')}</span></div>)}</Card>
    </div>
  )
}

export function OrderPage() {
  const { id = '' } = useParams(); const qc = useQueryClient(); const toast = useToast()
  const q = useQuery({ queryKey: ['order', id], queryFn: () => orderApi.one(id), refetchInterval: (c) => (c.state.data?.order.status === 'PENDING_PAYMENT' ? 5000 : false) })
  const [returning, setReturning] = useState(false); const [cancelling, setCancelling] = useState(false); const [reason, setReason] = useState('')
  const cancel = useMutation({ mutationFn: () => orderApi.cancel(id, reason.trim()), onSuccess: () => { qc.invalidateQueries({ queryKey: ['order', id] }); qc.invalidateQueries({ queryKey: ['orders'] }); toast('success', 'Order cancelled'); setCancelling(false) } })
  const nav = useNavigate()
  if (q.isLoading) return <StoreLayout><Spinner /></StoreLayout>
  if (q.error || !q.data) return <StoreLayout><Alert>{toApiError(q.error).message}</Alert></StoreLayout>
  const v = q.data; const o = v.order
  const canCancel = ['PENDING_PAYMENT', 'CONFIRMED'].includes(o.status) && v.fulfilments.every((f) => ['PENDING', 'CANCELLED'].includes(f.fulfilment.status))
  return (
    <StoreLayout>
      <div className="mb-4 flex flex-wrap items-center justify-between gap-2"><div><Link to="/orders" className="text-sm text-indigo-600 hover:underline">← My orders</Link><h1 className="text-2xl font-bold text-slate-900">Order {o.orderNumber}</h1></div>
        <div className="flex items-center gap-2"><Badge tone={orderTone(o.status)}>{label(o.status)}</Badge><Badge tone={orderTone(o.paymentStatus)}>{o.paymentStatus === 'COD_DUE' ? 'Pay on delivery' : label(o.paymentStatus)}</Badge></div></div>
      {new URLSearchParams(window.location.search).get('placed') && o.status !== 'CANCELLED' && <div className="mb-4"><Alert kind="success">Thank you! Your order has been placed. We will email updates as it ships.</Alert></div>}
      {o.status === 'PENDING_PAYMENT' && <div className="mb-4"><Alert kind="info">Waiting for payment. <button className="underline" onClick={() => nav(`/checkout/${o.checkoutId}`)}>Open payment page</button></Alert></div>}
      {o.cancelReason && <div className="mb-4"><Alert>Cancelled: {o.cancelReason}{o.paymentStatus === 'REFUNDED' ? ' Your payment has been refunded.' : ''}</Alert></div>}
      <OrderDetails v={v} />
      {o.status !== 'CANCELLED' && <div className="mt-4"><OrderDeliveryDetails orderId={o.id} titles={Object.fromEntries(v.items.map((i) => [i.sku, i.title]))} showShipments={false} /></div>}
      <div className="mt-4"><ShipmentsForOrder orderId={o.id} /></div>
      <div className="mt-4"><Card title="Order tracking"><OrderTimeline v={v} /></Card></div>
      {v.fulfilments.some((f) => f.fulfilment.status === 'DELIVERED') && <div className="mt-4"><Button variant="secondary" onClick={() => setReturning(true)}>Return items</Button></div>}
      {returning && <ReturnRequestModal orderId={o.id} onClose={() => setReturning(false)} />}
      {canCancel && <div className="mt-4"><Button variant="danger" onClick={() => setCancelling(true)}>Cancel order</Button></div>}
      {cancelling && <Modal title="Cancel order" onClose={() => setCancelling(false)}><div className="space-y-4">{cancel.error && <Alert>{toApiError(cancel.error).message}</Alert>}
        <TextField label="Why are you cancelling?" value={reason} onChange={(e) => setReason(e.target.value)} maxLength={300} /><div className="flex justify-end gap-2"><Button variant="secondary" onClick={() => setCancelling(false)}>Keep order</Button><Button variant="danger" disabled={reason.trim().length < 3} loading={cancel.isPending} onClick={() => cancel.mutate()}>Cancel order</Button></div></div></Modal>}
    </StoreLayout>
  )
}
