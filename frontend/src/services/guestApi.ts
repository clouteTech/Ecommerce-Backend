import { api } from './apiClient'
import type { Cart } from './cartApi'

/** Anonymous visitor tracking. All calls are best-effort: tracking never blocks or breaks the storefront. */
const KEY = 'guestSessionKey'
const read = () => { try { return localStorage.getItem(KEY) } catch { return null } }
const write = (v: string | null) => { try { v ? localStorage.setItem(KEY, v) : localStorage.removeItem(KEY) } catch { /* storage blocked */ } }

export type GuestActivity = 'PAGE_VIEW' | 'SEARCH' | 'PRODUCT_VIEW' | 'CATEGORY_VIEW' | 'ADD_TO_CART'

let creating: Promise<string | null> | null = null
async function ensureSession(): Promise<string | null> {
  const k = read(); if (k) return k
  creating ??= api.post<{ sessionKey: string }>('/api/guest/sessions').then((r) => { write(r.data.sessionKey); return r.data.sessionKey }).catch(() => null).finally(() => { creating = null })
  return creating
}

export const guestApi = {
  async track(type: GuestActivity, reference?: string, detail?: string) {
    const sessionKey = await ensureSession(); if (!sessionKey) return
    try { await api.post('/api/guest/activity', { sessionKey, type, reference: reference?.slice(0, 120), detail: detail?.slice(0, 200) }) }
    catch (e: unknown) { if ((e as { response?: { status?: number } }).response?.status === 404 || (e as { response?: { status?: number } }).response?.status === 410) write(null) }
  },
  /** Current session key (creating a session when a visitor first needs one). */
  session: ensureSession,
  forget: () => write(null),
  /**
   * After sign-in: move the visitor's cart into the customer's cart, link the browsing history to the customer, then forget the key.
   * Single flight, so two components asking at the same moment cannot add the cart twice. Returns the customer's cart when one was merged.
   */
  convert(): Promise<Cart | null> {
    const sessionKey = read(); if (!sessionKey) return Promise.resolve(null)
    flight ??= (async () => {
      let cart: Cart | null = null
      try { cart = (await api.post<Cart>('/api/customer/cart/claim', { sessionKey })).data } catch { /* nothing to claim */ }
      try { await api.post('/api/guest/sessions/convert', { sessionKey }) } catch { /* ignore */ }
      write(null); return cart
    })().finally(() => { flight = null })
    return flight
  },
}
let flight: Promise<Cart | null> | null = null

export interface GuestLine { sku: string; productId: string; productTitle: string; imageId?: string | null; attributes: Record<string, string>; quantity: number; unitPrice: number; lineTotal: number; available: number; purchasable: boolean }
export interface GuestCart { lines: GuestLine[]; itemCount: number; subtotal: number; note: string }

/** The signed-out visitor's cart; lives on the server (Redis) under the guest session. An expired session starts a new, empty one. */
async function guestCall<T>(run: (headers: Record<string, string>) => Promise<{ data: T }>, retry = true): Promise<T> {
  const key = await ensureSession(); if (!key) throw new Error('Could not start a browsing session')
  try { return (await run({ 'X-Guest-Session': key })).data }
  catch (e: unknown) {
    const code = (e as { response?: { data?: { code?: string } } }).response?.data?.code
    if (code === 'GUEST_SESSION_EXPIRED' && retry) { write(null); return guestCall(run, false) }
    throw e
  }
}
export const guestCart = {
  get: () => guestCall((h) => api.get<GuestCart>('/api/guest/cart', { headers: h })),
  add: (sku: string, quantity: number) => guestCall((h) => api.post<GuestCart>('/api/guest/cart/items', { sku, quantity }, { headers: h })),
  setQty: (sku: string, quantity: number) => guestCall((h) => api.put<GuestCart>(`/api/guest/cart/items/${encodeURIComponent(sku)}`, { quantity }, { headers: h })),
  remove: (sku: string) => guestCall((h) => api.delete<GuestCart>(`/api/guest/cart/items/${encodeURIComponent(sku)}`, { headers: h })),
}
