import { api } from './apiClient'

const d = <T,>(p: Promise<{ data: T }>) => p.then((r) => r.data)
export interface Order { id: string; orderNumber: string; userId: string; status: string; subtotal: number; discountTotal: number; shippingTotal: number; total: number; taxTotal: number; couponCode?: string | null; checkoutId: string; paymentMethod: 'ONLINE' | 'COD'; paymentStatus: string; cancelReason?: string | null; createdAt: string; updatedAt: string }
export interface OrderItem { id: string; sku: string; productId: string; sellerId: string; title: string; quantity: number; unitPrice: number; lineTotal: number; discountAmount: number; taxAmount: number; taxClass?: string; taxRate?: number; imageId?: string | null }
export interface OrderAddress { recipientName: string; phone: string; line1: string; line2?: string | null; city: string; state: string; postalCode: string }
export interface Fulfilment { id: string; orderId: string; sellerId: string; status: string; shippingFee: number; subtotal: number; createdAt: string }
export interface OrderHistory { id: string; fromStatus?: string | null; toStatus: string; reason: string; actor: string; createdAt: string }
export interface OrderView { order: Order; items: OrderItem[]; address?: OrderAddress | null; fulfilments: { fulfilment: Fulfilment; items: { sku: string; title: string; quantity: number }[] }[]; history: OrderHistory[]; taxBreakdown?: { taxClass: string; ratePercent: number; taxableIncludingTax: number; tax: number }[] }
export interface SellerOrder { fulfilment: Fulfilment; orderNumber: string; orderStatus: string; paymentStatus: string; address?: OrderAddress | null; items: OrderItem[]; orderedAt: string }
export interface Paged<T> { items: T[]; page: number; size: number; total: number; totalPages: number }
export interface Analytics { byStatus: Record<string, number>; revenue: number; orders: number; daily: { date: string; orders: number; revenue: number }[] }
export interface PaymentInit { paymentId: string; orderId: string; amount: number; currency: string; provider: string; attempt: number; simulator: boolean; status: string }

export const orderApi = {
  create: (checkoutId: string, paymentMethod: 'ONLINE' | 'COD') => d(api.post<OrderView>('/api/customer/orders', { checkoutId, paymentMethod })),
  mine: (page: number) => d(api.get<Paged<Order>>('/api/customer/orders', { params: { page, size: 8 } })),
  one: (id: string) => d(api.get<OrderView>(`/api/customer/orders/${id}`)),
  cancel: (id: string, reason: string) => d(api.post<OrderView>(`/api/customer/orders/${id}/cancel`, { reason })),
  pay: (orderId: string) => d(api.post<PaymentInit>('/api/customer/payments', { orderId })),
  simulate: (paymentId: string, outcome: 'SUCCESS' | 'FAILURE') => d(api.post<PaymentInit>(`/api/customer/payments/${paymentId}/simulate`, { outcome })),
  // seller
  sellerStats: () => d(api.get<Record<string, number>>('/api/seller/orders/stats')),
  sellerList: (params: { status: string; page: number; size: number }) => d(api.get<Paged<SellerOrder>>('/api/seller/orders', { params })),
  sellerAdvance: (id: string, status: 'PROCESSING' | 'PACKED') => d(api.post<SellerOrder>(`/api/seller/orders/${id}/status`, { status })),
  // admin
  adminList: (params: { status: string; q: string; page: number; size: number }) => d(api.get<Paged<Order>>('/api/admin/orders', { params })),
  adminOne: (id: string) => d(api.get<OrderView>(`/api/admin/orders/${id}`)),
  analytics: () => d(api.get<Analytics>('/api/admin/orders/analytics')),
}
