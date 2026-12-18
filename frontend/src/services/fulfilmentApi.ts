import { api } from './apiClient'

const d = <T,>(p: Promise<{ data: T }>) => p.then((r) => r.data)
export interface Paged<T> { items: T[]; page: number; size: number; total: number; totalPages: number }
export interface Carrier { id: string; code: string; name: string; trackingPrefix: string; estDays: number; active: boolean }
export interface Shipment { id: string; fulfilmentId: string; orderId: string; sellerId: string; carrier: string; trackingNumber: string; status: string; createdAt: string; shippingCost: number; estimatedDelivery?: string | null; deliveredAt?: string | null; orderNumber: string }
export interface ShipEvent { id: string; status: string; note: string; location?: string | null; createdAt: string }
export interface ShipmentView { shipment: Shipment; items: { id: string; sku: string; title: string; quantity: number }[]; events: ShipEvent[]; attempts: { id: string; attemptNo: number; outcome: string; note?: string | null; createdAt: string }[] }
export interface Tracking { trackingNumber: string; carrier: string; status: string; estimatedDelivery?: string | null; events: { status: string; note: string; location: string; at: string }[] }

export interface Ret { id: string; orderId: string; userId: string; sellerId: string; status: string; reason: string; comments?: string | null; createdAt: string; decisionNote?: string | null; refundAmount?: number | null; orderNumber: string; restock: boolean }
export interface RetItem { id: string; orderItemId: string; sku: string; quantity: number; title: string; refundAmount: number }
export interface RefundRow { id: string; returnId: string; orderId: string; amount: number; status: string; paymentRef?: string | null; createdAt: string; failureReason?: string | null; processedAt?: string | null; attempts: number }
export interface ReturnView { ret: Ret; items: RetItem[]; history: { id: string; fromStatus?: string | null; toStatus: string; note: string; actor: string; createdAt: string }[]; refund?: RefundRow | null }
export interface Eligibility { orderItemId: string; title: string; sku: string; quantity: number; returnable: number; eligible: boolean; why: string }

export const REASONS: [string, string][] = [['DEFECTIVE', 'Item is defective'], ['WRONG_ITEM', 'Wrong item received'], ['NOT_AS_DESCRIBED', 'Not as described'], ['DAMAGED_IN_TRANSIT', 'Damaged in transit'], ['NO_LONGER_NEEDED', 'No longer needed'], ['OTHER', 'Other']]

export const shippingApi = {
  track: (n: string) => d(api.get<Tracking>(`/api/track/${encodeURIComponent(n)}`)),
  forOrder: (orderId: string) => d(api.get<ShipmentView[]>('/api/customer/shipments', { params: { orderId } })),
  carriers: () => d(api.get<Carrier[]>('/api/seller/shipments/carriers')),
  sellerList: (page: number) => d(api.get<Paged<Shipment>>('/api/seller/shipments', { params: { page, size: 10 } })),
  sellerOne: (id: string) => d(api.get<ShipmentView>(`/api/seller/shipments/${id}`)),
  create: (fulfilmentId: string, carrier: string) => d(api.post<ShipmentView>('/api/seller/shipments', { fulfilmentId, carrier })),
  event: (id: string, b: { status: string; location?: string; note?: string }) => d(api.post<ShipmentView>(`/api/seller/shipments/${id}/events`, b)),
  adminList: (params: { status: string; q: string; page: number; size: number }) => d(api.get<Paged<Shipment>>('/api/admin/shipments', { params })),
  adminStats: () => d(api.get<Record<string, number>>('/api/admin/shipments/stats')),
  adminOne: (id: string) => d(api.get<ShipmentView>(`/api/admin/shipments/${id}`)),
  adminCarriers: () => d(api.get<Carrier[]>('/api/admin/shipments/carriers')),
  createCarrier: (b: { code: string; name: string; trackingPrefix: string; estDays: number }) => d(api.post<Carrier>('/api/admin/shipments/carriers', b)),
  updateCarrier: (id: string, b: { active: boolean; estDays?: number }) => d(api.put<Carrier>(`/api/admin/shipments/carriers/${id}`, b)),
}

export const returnsApi = (scope: 'customer' | 'seller' | 'admin') => ({
  list: (params: { status?: string; page: number; size: number }) => d(api.get<Paged<Ret>>(`/api/${scope}/returns`, { params })),
  one: (id: string) => d(api.get<ReturnView>(`/api/${scope}/returns/${id}`)),
})
export const returnActions = {
  eligibility: (orderId: string) => d(api.get<Eligibility[]>('/api/customer/returns/eligibility', { params: { orderId } })),
  request: (b: { orderId: string; items: { orderItemId: string; quantity: number }[]; reason: string; comments?: string }) => d(api.post<ReturnView[]>('/api/customer/returns', b)),
  cancel: (id: string) => d(api.post<ReturnView>(`/api/customer/returns/${id}/cancel`)),
  decide: (scope: 'seller' | 'admin', id: string, b: { approve: boolean; note?: string }) => d(api.post<ReturnView>(`/api/${scope}/returns/${id}/decision`, b)),
  received: (scope: 'seller' | 'admin', id: string) => d(api.post<ReturnView>(`/api/${scope}/returns/${id}/received`)),
  inspect: (scope: 'seller' | 'admin', id: string, b: { accept: boolean; restock: boolean; note?: string }) => d(api.post<ReturnView>(`/api/${scope}/returns/${id}/inspection`, b)),
  stats: () => d(api.get<Record<string, number>>('/api/admin/returns/stats')),
  refunds: (page: number) => d(api.get<Paged<RefundRow>>('/api/admin/refunds', { params: { page, size: 15 } })),
  retryRefund: (id: string) => d(api.post<ReturnView>(`/api/admin/refunds/${id}/retry`)),
}
