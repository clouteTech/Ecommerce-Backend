import { api } from './apiClient'
import type { DeliveryEstimate } from './shippingApi'

const d = <T,>(p: Promise<{ data: T }>) => p.then((r) => r.data)
export interface CartLine { itemId: string; sku: string; productId: string; productTitle: string; sellerId: string; imageId?: string | null; attributes: Record<string, string>; quantity: number; unitPrice: number; priceAtAdd: number; promoDiscountPerUnit: number; promotionName?: string | null; couponShare: number; lineTotal: number; available: number; problems: string[] }
export interface Cart { cartId: string; lines: CartLine[]; subtotal: number; promotionDiscount: number; couponDiscount: number; shipping: number; total: number; couponCode?: string | null; couponMessage?: string | null; checkoutReady: boolean; itemCount: number }
export interface Checkout { id: string; orderRef: string; status: string; total: number; expiresAt: string; snapshot: { lines: CartLine[]; address: Record<string, string>; subtotal: number; promotionDiscount: number; couponDiscount: number; shipping: number; total: number; couponCode?: string | null; delivery?: DeliveryEstimate | null } }

export const cartApi = {
  get: () => d(api.get<Cart>('/api/customer/cart')),
  add: (sku: string, quantity: number) => d(api.post<Cart>('/api/customer/cart/items', { sku, quantity })),
  setQty: (id: string, quantity: number) => d(api.put<Cart>(`/api/customer/cart/items/${id}`, { quantity })),
  remove: (id: string) => d(api.delete<Cart>(`/api/customer/cart/items/${id}`)),
  clear: () => d(api.delete<Cart>('/api/customer/cart')),
  merge: (items: { sku: string; quantity: number }[]) => d(api.post<Cart>('/api/customer/cart/merge', { items })),
  applyCoupon: (code: string) => d(api.put<Cart>('/api/customer/cart/coupon', { code })),
  removeCoupon: () => d(api.delete<Cart>('/api/customer/cart/coupon')),
  checkout: (addressId: string, key: string) => d(api.post<Checkout>('/api/customer/checkout', { addressId }, { headers: { 'Idempotency-Key': key } })),
  getCheckout: (id: string) => d(api.get<Checkout>(`/api/customer/checkout/${id}`)),
  cancelCheckout: (id: string) => d(api.post<Checkout>(`/api/customer/checkout/${id}/cancel`)),
}
