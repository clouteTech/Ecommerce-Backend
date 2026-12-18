import { useEffect, useRef, useState } from 'react'
import { Link, useNavigate } from 'react-router-dom'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import StoreLayout from '../../layouts/StoreLayout'
import SecureImage from '../../components/SecureImage'
import { Alert, Badge, Button, Card, Spinner, TextField } from '../../components/ui'
import { useToast } from '../../components/feedback'
import { cartApi, type Cart } from '../../services/cartApi'
import { guestApi, guestCart } from '../../services/guestApi'
import { customerApi } from '../../services/customerApi'
import { inr, publicImagePath } from '../../services/catalogApi'
import { toApiError } from '../../services/apiClient'
import { AddressModal } from '../customer/CustomerPages'
import { ConsentGate } from '../consents/ConsentPages'
import { CartDeliveryEstimates, CheckoutDeliveryEstimate } from '../delivery/DeliveryEstimate'
import type { DeliveryEstimate } from '../../services/shippingApi'

const deliveryItems = (lines: { sku: string; quantity: number }[]) => lines.map((l) => ({ sku: l.sku, quantity: l.quantity }))
const titlesOf = (lines: { sku: string; productTitle: string }[]) => Object.fromEntries(lines.map((l) => [l.sku, l.productTitle]))

const PROBLEM: Record<string, string> = { UNAVAILABLE: 'No longer available', OUT_OF_STOCK: 'Out of stock', INSUFFICIENT_STOCK: 'Not enough stock', PRICE_CHANGED: 'Price changed' }

export function useCart(enabled = true) {
  return useQuery({ queryKey: ['cart'], queryFn: cartApi.get, enabled })
}

export function Summary({ cart }: { cart: Pick<Cart, 'subtotal' | 'promotionDiscount' | 'couponDiscount' | 'shipping' | 'total'> & { couponCode?: string | null } }) {
  const row = (l: string, v: string, cls = '') => <div className={`flex justify-between ${cls}`}><dt className="text-slate-600">{l}</dt><dd>{v}</dd></div>
  return (
    <dl className="space-y-2 text-sm">
      {row('Subtotal', inr(cart.subtotal))}
      {cart.promotionDiscount > 0 && row('Offers', `− ${inr(cart.promotionDiscount)}`, 'text-green-700')}
      {cart.couponDiscount > 0 && row(`Coupon ${cart.couponCode ?? ''}`, `− ${inr(cart.couponDiscount)}`, 'text-green-700')}
      {row('Shipping', cart.shipping > 0 ? inr(cart.shipping) : 'Free')}
      <div className="flex justify-between border-t pt-2 text-base font-bold"><dt>Total</dt><dd data-testid="cart-total">{inr(cart.total)}</dd></div>
      <p className="text-xs text-slate-500">Prices include applicable taxes.</p>
    </dl>
  )
}

export function CartPage() {
  const qc = useQueryClient(); const toast = useToast(); const nav = useNavigate()
  const [code, setCode] = useState('')
  const cart = useCart()
  const set = (c: Cart) => qc.setQueryData(['cart'], c)
  // what the visitor put in the guest cart before signing in is claimed once
  const claimed = useRef(false)   // React strict mode runs effects twice in development; announce the merge once
  useEffect(() => { if (claimed.current) return; claimed.current = true; guestApi.convert().then((c) => { if (c) { set(c); toast('success', 'Items you chose earlier were added to your cart') } }) /* eslint-disable-next-line react-hooks/exhaustive-deps */ }, [])
  const qty = useMutation({ mutationFn: (v: { id: string; q: number }) => cartApi.setQty(v.id, v.q), onSuccess: set, onError: (e) => { toast('error', toApiError(e).message); qc.invalidateQueries({ queryKey: ['cart'] }) } })
  const rm = useMutation({ mutationFn: cartApi.remove, onSuccess: (c) => { set(c); toast('success', 'Item removed') }, onError: (e) => toast('error', toApiError(e).message) })
  const apply = useMutation({ mutationFn: () => cartApi.applyCoupon(code.trim()), onSuccess: (c) => { set(c); setCode(''); toast('success', `Coupon ${c.couponCode} applied`) } })
  const unapply = useMutation({ mutationFn: cartApi.removeCoupon, onSuccess: set })
  const clear = useMutation({ mutationFn: cartApi.clear, onSuccess: set })
  if (cart.isLoading) return <StoreLayout><Spinner /></StoreLayout>
  if (cart.error || !cart.data) return <StoreLayout><Alert>{toApiError(cart.error).message}</Alert></StoreLayout>
  const c = cart.data
  return (
    <StoreLayout>
      <h1 className="mb-4 text-2xl font-bold text-slate-900">Shopping cart {c.itemCount > 0 && <span className="text-base font-normal text-slate-500">({c.itemCount} items)</span>}</h1>
      {c.lines.length === 0 ? <Card><p className="text-slate-600">Your cart is empty. <Link to="/shop" className="text-indigo-600 hover:underline">Continue shopping</Link></p></Card> : (
        <div className="grid gap-6 lg:grid-cols-[1fr_22rem]">
          <ul className="space-y-3">
            {c.lines.map((l) => (
              <li key={l.itemId} className="flex gap-4 rounded-xl border border-slate-200 bg-white p-3">
                <Link to={`/shop/products/${l.productId}`}><SecureImage isPublic path={l.imageId ? publicImagePath(l.productId, l.imageId) : null} alt={l.productTitle} className="h-24 w-24 rounded-lg" /></Link>
                <div className="flex-1 space-y-1">
                  <Link to={`/shop/products/${l.productId}`} className="font-medium text-slate-900 hover:text-indigo-600">{l.productTitle}</Link>
                  <div className="text-xs text-slate-500">{Object.entries(l.attributes).map(([k, v]) => `${k}: ${v}`).join(' · ')} · SKU {l.sku}</div>
                  <div className="flex flex-wrap gap-1">{l.problems.map((p) => <Badge key={p} tone={p === 'PRICE_CHANGED' ? 'amber' : 'red'}>{PROBLEM[p] ?? p}</Badge>)}</div>
                  {l.problems.includes('PRICE_CHANGED') && <p className="text-xs text-amber-700">Was {inr(l.priceAtAdd)}, now {inr(l.unitPrice)}. The new price applies.</p>}
                  {l.promotionName && <p className="text-xs text-green-700">{l.promotionName}: saves {inr(l.promoDiscountPerUnit)} each</p>}
                  <div className="flex items-center gap-3 pt-1">
                    <label className="text-sm">Qty <select aria-label={`Quantity for ${l.productTitle}`} className="ml-1 rounded border border-slate-300 px-2 py-1" value={l.quantity} disabled={qty.isPending} onChange={(e) => qty.mutate({ id: l.itemId, q: Number(e.target.value) })}>{Array.from({ length: 10 }, (_, i) => i + 1).map((n) => <option key={n}>{n}</option>)}</select></label>
                    <button className="text-sm text-red-600 hover:underline" aria-label={`Remove ${l.productTitle}`} onClick={() => rm.mutate(l.itemId)}>Remove</button>
                  </div>
                </div>
                <div className="text-right font-semibold">{inr(l.lineTotal)}</div>
              </li>))}
            <li><Button variant="secondary" loading={clear.isPending} onClick={() => clear.mutate()}>Clear cart</Button></li>
          </ul>
          <aside className="space-y-4">
            <CartDeliveryEstimates items={deliveryItems(c.lines)} titles={titlesOf(c.lines)} />
            <Card title="Coupon">
              {c.couponCode ? <div className="flex items-center justify-between text-sm"><span><Badge tone="green">{c.couponCode}</Badge> applied</span><button className="text-red-600 hover:underline" onClick={() => unapply.mutate()}>Remove</button></div> : (
                <form className="flex gap-2" onSubmit={(e) => { e.preventDefault(); if (code.trim()) apply.mutate() }}>
                  <div className="flex-1"><TextField label="Coupon code" value={code} onChange={(e) => setCode(e.target.value.toUpperCase())} /></div><Button type="submit" variant="secondary" className="self-end" loading={apply.isPending} disabled={code.trim().length < 4}>Apply</Button></form>)}
              {apply.error && <div className="mt-2"><Alert>{toApiError(apply.error).message}</Alert></div>}
              {c.couponMessage && !c.couponCode && <div className="mt-2"><Alert kind="info">{c.couponMessage}</Alert></div>}
            </Card>
            <Card title="Order summary"><Summary cart={c} />
              <Button className="mt-4 w-full" disabled={!c.checkoutReady} onClick={() => nav('/checkout')}>Proceed to checkout</Button>
              {!c.checkoutReady && <p className="mt-2 text-xs text-red-600">Remove or fix the unavailable items to continue.</p>}</Card>
          </aside>
        </div>)}
    </StoreLayout>
  )
}

export function CheckoutPage() {
  const nav = useNavigate(); const qc = useQueryClient(); const toast = useToast()
  const cart = useCart(); const addresses = useQuery({ queryKey: ['addresses'], queryFn: customerApi.addresses })
  const [sel, setSel] = useState<string>(''); const [adding, setAdding] = useState(false)
  const [key] = useState(() => crypto.randomUUID()) // one key per checkout page: double clicks can never create two checkouts
  const [consentOk, setConsentOk] = useState(false)
  const [delivery, setDelivery] = useState<DeliveryEstimate | null>(null)
  const chosen = sel || addresses.data?.find((a) => a.defaultAddress)?.id || addresses.data?.[0]?.id || ''
  const go = useMutation({ mutationFn: () => cartApi.checkout(chosen, key), onSuccess: (k) => { qc.invalidateQueries({ queryKey: ['cart'] }); toast('success', 'Stock reserved for you'); nav(`/checkout/${k.id}`) } })
  if (cart.isLoading || addresses.isLoading) return <StoreLayout><Spinner /></StoreLayout>
  if (cart.error || !cart.data) return <StoreLayout><Alert>{toApiError(cart.error).message}</Alert></StoreLayout>
  const c = cart.data
  if (c.lines.length === 0) return <StoreLayout><Card><p>Your cart is empty. <Link to="/shop" className="text-indigo-600 hover:underline">Continue shopping</Link></p></Card></StoreLayout>
  return (
    <StoreLayout>
      <h1 className="mb-4 text-2xl font-bold text-slate-900">Checkout</h1>
      <div className="grid gap-6 lg:grid-cols-[1fr_22rem]">
        <div className="space-y-4">
          <Card title="1. Delivery address">
            {addresses.data?.length === 0 && <p className="mb-3 text-sm text-slate-600">Add a delivery address to continue.</p>}
            <div role="radiogroup" aria-label="Delivery address" className="space-y-2">
              {addresses.data?.map((a) => (
                <label key={a.id} className={`flex cursor-pointer gap-3 rounded-lg border p-3 text-sm ${chosen === a.id ? 'border-indigo-600 bg-indigo-50' : 'border-slate-200'}`}>
                  <input type="radio" name="address" checked={chosen === a.id} onChange={() => setSel(a.id)} />
                  <span><span className="font-medium">{a.label}</span> {a.defaultAddress && <Badge tone="green">Default</Badge>}<br />{a.recipientName} · {a.phone}<br />{a.line1}{a.line2 ? `, ${a.line2}` : ''}, {a.city}, {a.state} {a.postalCode}</span>
                </label>))}
            </div>
            <Button variant="secondary" className="mt-3" onClick={() => setAdding(true)}>Add a new address</Button>
          </Card>
          <CheckoutDeliveryEstimate pincode={addresses.data?.find((a) => a.id === chosen)?.postalCode} items={deliveryItems(c.lines)} titles={titlesOf(c.lines)} onResult={setDelivery} />
          <Card title="2. Review items"><ul className="divide-y text-sm">{c.lines.map((l) => <li key={l.itemId} className="flex justify-between py-2"><span>{l.productTitle} × {l.quantity}</span><span>{inr(l.lineTotal)}</span></li>)}</ul></Card>
        </div>
        <aside><Card title="Order summary"><Summary cart={c} />
          {delivery?.serviceable === false && <div className="mt-3"><Alert>We cannot deliver to this address's pincode yet. Choose another address.</Alert></div>}
          {go.error && <div className="mt-3"><Alert>{toApiError(go.error).message}</Alert></div>}
          <div className="mt-4"><ConsentGate onReady={setConsentOk} /></div>
          <Button className="mt-4 w-full" disabled={!chosen || !c.checkoutReady || !consentOk || delivery?.serviceable === false} loading={go.isPending} onClick={() => go.mutate()}>Continue to payment</Button>
          <p className="mt-2 text-xs text-slate-500">We reserve your items for 30 minutes while you pay. Prices and stock are checked again on our servers.</p>
          <Link to="/cart" className="mt-2 inline-block text-sm text-indigo-600 hover:underline">← Back to cart</Link></Card></aside>
      </div>
      {adding && <AddressModal onClose={() => { setAdding(false); qc.invalidateQueries({ queryKey: ['addresses'] }) }} />}
    </StoreLayout>
  )
}

/** Cart of a signed-out visitor. Prices are live; offers, coupons and shipping are worked out after sign-in. */
export function GuestCartPage() {
  const qc = useQueryClient(); const toast = useToast()
  const cart = useQuery({ queryKey: ['guest-cart'], queryFn: guestCart.get, retry: false })
  const set = (c: Awaited<ReturnType<typeof guestCart.get>>) => qc.setQueryData(['guest-cart'], c)
  const qty = useMutation({ mutationFn: (v: { sku: string; q: number }) => guestCart.setQty(v.sku, v.q), onSuccess: set, onError: (e) => { toast('error', toApiError(e).message); qc.invalidateQueries({ queryKey: ['guest-cart'] }) } })
  const rm = useMutation({ mutationFn: guestCart.remove, onSuccess: (c) => { set(c); toast('success', 'Item removed') }, onError: (e) => toast('error', toApiError(e).message) })
  if (cart.isLoading) return <StoreLayout><Spinner /></StoreLayout>
  const c = cart.data
  return (
    <StoreLayout>
      <h1 className="mb-4 text-2xl font-bold text-slate-900">Your cart</h1>
      {cart.error && <Alert>{toApiError(cart.error).message}</Alert>}
      {c && c.lines.length === 0 && <Card><p className="text-sm text-slate-600">Your cart is empty. <Link className="text-indigo-600 hover:underline" to="/shop">Browse products</Link></p></Card>}
      {c && c.lines.length > 0 && (
        <div className="grid gap-6 lg:grid-cols-[1fr_20rem]">
          <ul className="space-y-3">{c.lines.map((l) => (
            <li key={l.sku} className="flex gap-4 rounded-xl border border-slate-200 bg-white p-3">
              <Link to={`/shop/products/${l.productId}`}><SecureImage isPublic path={l.imageId ? publicImagePath(l.productId, l.imageId) : null} alt={l.productTitle} className="h-24 w-24 rounded-lg" /></Link>
              <div className="flex-1 text-sm">
                <Link to={`/shop/products/${l.productId}`} className="font-medium text-slate-900 hover:text-indigo-600">{l.productTitle}</Link>
                <div className="text-xs text-slate-500">{Object.entries(l.attributes ?? {}).map(([k, v]) => `${k}: ${v}`).join(' · ')}</div>
                {!l.purchasable && <Badge tone="red">{l.available === 0 ? 'Out of stock' : `Only ${l.available} left`}</Badge>}
                <div className="mt-2 flex items-center gap-3">
                  <label className="text-sm">Qty <select aria-label={`Quantity for ${l.productTitle}`} className="ml-1 rounded border border-slate-300 px-2 py-1" value={l.quantity} onChange={(e) => qty.mutate({ sku: l.sku, q: Number(e.target.value) })}>{Array.from({ length: 10 }, (_, i) => i + 1).map((n) => <option key={n}>{n}</option>)}</select></label>
                  <button className="text-sm text-red-600 hover:underline" aria-label={`Remove ${l.productTitle}`} onClick={() => rm.mutate(l.sku)}>Remove</button>
                </div>
              </div>
              <div className="text-right text-sm font-semibold">{inr(l.lineTotal)}</div>
            </li>))}</ul>
          <aside className="space-y-4"><CartDeliveryEstimates items={deliveryItems(c.lines)} titles={titlesOf(c.lines)} /><Card title="Summary">
            <dl className="space-y-1 text-sm"><div className="flex justify-between"><dt>Items</dt><dd>{c.itemCount}</dd></div><div className="flex justify-between font-bold"><dt>Subtotal</dt><dd data-testid="guest-subtotal">{inr(c.subtotal)}</dd></div></dl>
            <p className="mt-2 text-xs text-slate-500">{c.note}</p>
            <Link to="/login" state={{ from: '/cart' }} className="mt-4 block rounded-lg bg-indigo-600 px-4 py-2 text-center text-sm font-semibold text-white">Sign in to check out</Link>
            <Link to="/register" className="mt-2 block text-center text-sm text-indigo-600 hover:underline">New here? Create an account</Link>
          </Card></aside>
        </div>)}
    </StoreLayout>
  )
}
