import { useEffect, useId, useState, type FormEvent } from 'react'
import { useMutation, useQuery } from '@tanstack/react-query'
import { Alert, Badge, Button, Card, Spinner } from '../../components/ui'
import { toApiError } from '../../services/apiClient'
import {
  formatDeliveryDate, formatDeliveryWindow, pincodeError, shippingApi,
  type DeliveryEstimate, type EstimateItem, type LineEstimate,
} from '../../services/shippingApi'

const STORAGE_KEY = 'shop.deliveryPincode'

/** The shopper's last delivery pincode (not personal enough to need the server; kept in this browser only). */
export function useDeliveryPincode(): [string, (p: string) => void] {
  const [pin, setPin] = useState<string>(() => { try { return localStorage.getItem(STORAGE_KEY) ?? '' } catch { return '' } })
  const save = (p: string) => { setPin(p); try { localStorage.setItem(STORAGE_KEY, p) } catch { /* private mode */ } }
  return [pin, save]
}

/** "Delivery to [pincode] [Check]" with client-side validation; the server validates again. */
export function PincodeForm({ initial = '', loading, onCheck, buttonLabel = 'Check' }: { initial?: string; loading?: boolean; onCheck: (pincode: string) => void; buttonLabel?: string }) {
  const [value, setValue] = useState(initial)
  const [error, setError] = useState<string | null>(null)
  const id = useId()
  useEffect(() => { setValue(initial) }, [initial])
  const submit = (e: FormEvent) => {
    e.preventDefault()
    const err = pincodeError(value); setError(err)
    if (!err) onCheck(value.trim())
  }
  return (
    <form onSubmit={submit} noValidate className="flex flex-wrap items-start gap-2" aria-label="Check delivery">
      <div>
        <label htmlFor={id} className="mb-1 block text-sm font-medium text-slate-700">Delivery to</label>
        <input id={id} value={value} inputMode="numeric" autoComplete="postal-code" maxLength={6} placeholder="Enter pincode"
          aria-invalid={!!error} aria-describedby={error ? `${id}-err` : undefined}
          onChange={(e) => { setValue(e.target.value.replace(/[^0-9]/g, '').slice(0, 6)); setError(null) }}
          className={`w-36 rounded-lg border px-3 py-2.5 text-sm shadow-sm outline-none focus:ring-2 focus:ring-indigo-500 ${error ? 'border-red-500' : 'border-slate-300'}`} />
        {error && <p id={`${id}-err`} role="alert" className="mt-1 text-xs text-red-600">{error}</p>}
      </div>
      <Button type="submit" variant="secondary" className="mt-6" loading={loading}>{buttonLabel}</Button>
    </form>
  )
}

function km(n?: number | null) { return n == null ? '' : `${Math.round(n).toLocaleString('en-IN')} km` }

/** Headline for one estimate: available / not available and the expected window. */
export function DeliverySummary({ e, showDistance = true }: { e: DeliveryEstimate; showDistance?: boolean }) {
  if (e.status === 'INVALID_PINCODE') return <div data-testid="delivery-result"><Alert>{e.message}</Alert></div>
  if (!e.serviceable) return <div data-testid="delivery-result" className="space-y-1"><Badge tone="red">Delivery not available</Badge><p className="text-sm text-slate-600">{e.message}</p></div>
  const place = e.destination?.placeName ? `${e.destination.placeName}, ` : ''
  const first = e.deliveryEstimates.find((l) => l.status === 'DELIVERABLE')
  return (
    <div data-testid="delivery-result" className="space-y-1 text-sm">
      <div className="flex flex-wrap items-center gap-2">
        {e.deliverable ? <Badge tone="green">Delivery available</Badge> : first ? <Badge tone="amber">Partly available</Badge> : <Badge tone="amber">Delivery date unavailable</Badge>}
        <span className="text-slate-500">to {place}{e.destination?.state ?? ''} {e.pincode}</span>
      </div>
      {e.estimatedDeliveryEnd && <p className="text-base font-semibold text-slate-900" data-testid="delivery-window">Expected delivery: {formatDeliveryWindow(e.estimatedDeliveryStart, e.estimatedDeliveryEnd)}</p>}
      {showDistance && first?.distanceKm != null && !e.splitShipment && (
        <p className="text-xs text-slate-500">Ships from our {first.warehouseCity ?? 'nearest'} warehouse, about {km(first.distanceKm)} away{e.distanceBasis === 'STRAIGHT_LINE' ? ' (straight line)' : ''}.</p>)}
      {!e.deliverable && !first && <p className="text-xs text-slate-500">{e.deliveryEstimates[0]?.message ?? e.message}</p>}
      {e.codAvailable && e.deliverable && <p className="text-xs text-slate-500">Cash on delivery available.</p>}
    </div>
  )
}

const LINE_LABEL: Record<string, string> = { OUT_OF_STOCK: 'Out of stock', INSUFFICIENT_STOCK: 'Not enough stock', UNKNOWN_SKU: 'Unavailable', LOCATION_UNAVAILABLE: 'Date confirmed at checkout' }

/** Per-item dates and, when items leave from different warehouses, the separate packages. */
export function DeliveryBreakdown({ e, titles = {} }: { e: DeliveryEstimate; titles?: Record<string, string> }) {
  if (!e.serviceable || e.deliveryEstimates.length === 0) return null
  const name = (l: Pick<LineEstimate, 'sku'>) => titles[l.sku] ?? l.sku
  return (
    <div className="space-y-3 text-sm">
      <ul className="divide-y rounded-lg border border-slate-200" aria-label="Delivery estimate per item">
        {e.deliveryEstimates.map((l) => (
          <li key={l.sku} className="flex flex-wrap items-center justify-between gap-2 px-3 py-2">
            <span>{name(l)} <span className="text-slate-400">× {l.quantity}</span></span>
            {l.status === 'DELIVERABLE'
              ? <span className="text-right"><span className="font-medium">{formatDeliveryWindow(l.estimatedDeliveryStart, l.estimatedDeliveryEnd)}</span>
                  <span className="block text-xs text-slate-500">{l.warehouseCity ?? l.warehouseCode} · {km(l.distanceKm)} · {l.minDeliveryDays}–{l.maxDeliveryDays} business days after dispatch</span></span>
              : <Badge tone={l.status === 'LOCATION_UNAVAILABLE' ? 'amber' : 'red'}>{LINE_LABEL[l.status] ?? l.status}</Badge>}
          </li>))}
      </ul>
      {e.splitShipment && (
        <div role="note" className="rounded-lg bg-amber-50 p-3 text-amber-900" data-testid="split-shipment">
          <p className="font-medium">Your order will arrive in {e.shipments.length} packages</p>
          <ul className="mt-1 list-disc pl-5">{e.shipments.map((s) => <li key={s.warehouseCode}>From {s.warehouseCity ?? s.warehouseCode}: {s.skus.map((k) => titles[k] ?? k).join(', ')} — by {formatDeliveryDate(s.estimatedDeliveryEnd)}</li>)}</ul>
        </div>)}
    </div>
  )
}

/** Product page: Delivery to [pincode] [Check]. Recalculated whenever the pincode or the chosen variant changes. */
export function ProductDeliveryCheck({ productId, sku }: { productId: string; sku?: string }) {
  const [pin, setPin] = useDeliveryPincode()
  const check = useMutation({ mutationFn: (p: string) => shippingApi.productEstimate(productId, p, sku, 1) })
  // a different variant may sit in another warehouse: re-check the remembered pincode
  useEffect(() => { if (pin && sku) check.mutate(pin) /* eslint-disable-next-line react-hooks/exhaustive-deps */ }, [sku, productId])
  return (
    <section aria-label="Delivery" className="rounded-xl border border-slate-200 bg-white p-4">
      <PincodeForm initial={pin} loading={check.isPending} onCheck={(p) => { setPin(p); check.mutate(p) }} />
      <div className="mt-3" aria-live="polite">
        {check.isPending && <p className="text-sm text-slate-500" role="status">Checking delivery…</p>}
        {check.error && <Alert>{toApiError(check.error).message}</Alert>}
        {check.data && !check.isPending && <DeliverySummary e={check.data} />}
      </div>
    </section>
  )
}

/** Cart: estimates for every line, recalculated when the pincode or the cart changes. */
export function CartDeliveryEstimates({ items, titles }: { items: EstimateItem[]; titles: Record<string, string> }) {
  const [pin, setPin] = useDeliveryPincode()
  const key = items.map((i) => `${i.sku}:${i.quantity}`).join(',')
  const q = useQuery({ queryKey: ['delivery-estimate', pin, key], queryFn: () => shippingApi.estimate(pin, items), enabled: !!pin && items.length > 0, retry: false, staleTime: 60_000 })
  return (
    <Card title="Delivery">
      <PincodeForm initial={pin} loading={q.isFetching} onCheck={(p) => (p === pin ? void q.refetch() : setPin(p))} />
      <div className="mt-3 space-y-3" aria-live="polite">
        {q.isFetching && !q.data && <Spinner label="Calculating delivery dates" />}
        {q.error && <Alert>{toApiError(q.error).message}</Alert>}
        {q.data && <><DeliverySummary e={q.data} showDistance={false} /><DeliveryBreakdown e={q.data} titles={titles} /></>}
      </div>
    </Card>
  )
}

/** Checkout: the selected address's pincode, revalidated with live stock before the customer confirms. */
export function CheckoutDeliveryEstimate({ pincode, items, titles, onResult }: { pincode?: string; items: EstimateItem[]; titles: Record<string, string>; onResult?: (e: DeliveryEstimate | null) => void }) {
  const key = items.map((i) => `${i.sku}:${i.quantity}`).join(',')
  const q = useQuery({ queryKey: ['delivery-estimate', pincode, key], queryFn: () => shippingApi.estimate(pincode!, items), enabled: !!pincode && items.length > 0, retry: false })
  useEffect(() => { onResult?.(q.data ?? null) /* eslint-disable-next-line react-hooks/exhaustive-deps */ }, [q.data])
  return (
    <Card title="Delivery estimate">
      {!pincode ? <p className="text-sm text-slate-600">Choose a delivery address to see when your order will arrive.</p>
        : q.isLoading ? <Spinner label={`Checking delivery to ${pincode}`} />
        : q.error ? <Alert>{toApiError(q.error).message}</Alert>
        : q.data ? <div className="space-y-3"><DeliverySummary e={q.data} showDistance={false} /><DeliveryBreakdown e={q.data} titles={titles} />
            <p className="text-xs text-slate-500">Dates count business days (Sundays and public holidays excluded) and are confirmed when you continue to payment.</p></div>
        : null}
    </Card>
  )
}

/** Payment page: the estimate stored with the checkout (the one the order will be promised with). */
export function PromisedDelivery({ e, titles }: { e?: DeliveryEstimate | null; titles: Record<string, string> }) {
  if (!e) return null
  return <Card title="Estimated delivery"><div className="space-y-3"><DeliverySummary e={e} showDistance={false} /><DeliveryBreakdown e={e} titles={titles} /></div></Card>
}

/** Order details: promised window, per-shipment dates and tracking. */
export function OrderDeliveryDetails({ orderId, titles = {}, showShipments = true }: { orderId: string; titles?: Record<string, string>; showShipments?: boolean }) {
  const q = useQuery({ queryKey: ['delivery-details', orderId], queryFn: () => shippingApi.deliveryDetails(orderId), retry: false })
  if (q.isLoading) return <Card title="Delivery"><Spinner label="Loading delivery details" /></Card>
  if (q.error) return <Card title="Delivery"><Alert>{toApiError(q.error).message}</Alert></Card>
  const v = q.data!
  return (
    <Card title="Delivery">
      <dl className="grid gap-2 text-sm sm:grid-cols-3">
        <div><dt className="text-slate-500">Order number</dt><dd className="font-medium">{v.orderNumber}</dd></div>
        <div><dt className="text-slate-500">Delivery pincode</dt><dd className="font-medium">{v.deliveryPincode ?? '—'}</dd></div>
        <div><dt className="text-slate-500">Estimated delivery</dt><dd className="font-medium" data-testid="order-delivery-window">{formatDeliveryWindow(v.estimatedDeliveryStart, v.estimatedDeliveryEnd) || 'Not available'}</dd></div>
      </dl>
      {v.promised && <div className="mt-3"><DeliveryBreakdown e={v.promised} titles={titles} /></div>}
      {showShipments && v.shipments.length > 0 && (
        <ul className="mt-4 space-y-3 text-sm" aria-label="Shipments">
          {v.shipments.map((s) => (
            <li key={s.shipmentId} className="rounded-lg border border-slate-200 p-3">
              <div className="flex flex-wrap items-center justify-between gap-2">
                <span><span className="font-medium">{s.carrier}</span> · <span className="font-mono">{s.trackingNumber}</span></span>
                <Badge tone={s.status === 'DELIVERED' ? 'green' : s.status === 'FAILED_ATTEMPT' || s.status === 'RETURNED_TO_SELLER' ? 'red' : 'indigo'}>{s.status.replace(/_/g, ' ').toLowerCase()}</Badge>
              </div>
              <p className="mt-1 text-slate-600">{s.deliveredAt ? `Delivered ${new Date(s.deliveredAt).toLocaleDateString()}` : `Expected ${formatDeliveryWindow(s.estimatedDeliveryStart, s.estimatedDelivery)}`} · {s.items.map((i) => `${i.title} × ${i.quantity}`).join(', ')}</p>
              {s.events.length > 0 && <ol className="mt-2 space-y-1 border-l-2 border-indigo-200 pl-3 text-xs">{s.events.map((ev, i) => <li key={i}><span className="font-medium">{ev.status.replace(/_/g, ' ').toLowerCase()}</span> — {ev.note}{ev.location ? `, ${ev.location}` : ''} <span className="text-slate-400">{new Date(ev.at).toLocaleString()}</span></li>)}</ol>}
            </li>))}
        </ul>)}
      {showShipments && v.shipments.length === 0 && <p className="mt-3 text-xs text-slate-500">Tracking appears here once the seller ships your order.</p>}
    </Card>
  )
}
