import { api } from './apiClient'

const d = <T,>(p: Promise<{ data: T }>) => p.then((r) => r.data)

export type PincodeStatus = 'INVALID_PINCODE' | 'NOT_SERVICEABLE' | 'SERVICEABLE'
export type LineStatus = 'DELIVERABLE' | 'OUT_OF_STOCK' | 'INSUFFICIENT_STOCK' | 'UNKNOWN_SKU' | 'LOCATION_UNAVAILABLE'
export type ShippingMethod = 'STANDARD' | 'EXPRESS'

export interface Destination { pincode: string; placeName?: string | null; district?: string | null; state?: string | null }
export interface ServiceabilityResult { pincode: string; valid: boolean; serviceable: boolean; status: PincodeStatus; message: string; destination?: Destination | null; codAvailable: boolean; expressAvailable: boolean; carriers: string[] }
export interface LineEstimate {
  sku: string; quantity: number; status: LineStatus; message?: string | null
  warehouseCode?: string | null; warehouseCity?: string | null; warehouseState?: string | null
  distanceKm?: number | null; processingDays?: number | null; minDeliveryDays?: number | null; maxDeliveryDays?: number | null
  estimatedDispatchDate?: string | null; estimatedDeliveryStart?: string | null; estimatedDeliveryEnd?: string | null
}
export interface ShipmentGroup { warehouseCode: string; warehouseCity?: string | null; skus: string[]; distanceKm?: number | null; estimatedDeliveryStart?: string | null; estimatedDeliveryEnd?: string | null }
export interface DeliveryEstimate {
  serviceable: boolean; deliverable: boolean; pincode: string; status: PincodeStatus; message: string; destination?: Destination | null
  shippingMethod: ShippingMethod; distanceBasis?: string | null; calculatedAt: string
  deliveryEstimates: LineEstimate[]; shipments: ShipmentGroup[]; splitShipment: boolean
  estimatedDeliveryStart?: string | null; estimatedDeliveryEnd?: string | null; codAvailable: boolean
}
export interface TrackingEvent { status: string; note: string; location?: string | null; at: string }
export interface ShipmentDetail { shipmentId: string; carrier: string; trackingNumber: string; status: string; estimatedDeliveryStart?: string | null; estimatedDelivery?: string | null; deliveredAt?: string | null; items: { sku: string; title: string; quantity: number }[]; events: TrackingEvent[] }
export interface DeliveryDetails {
  orderId: string; orderNumber: string; deliveryPincode?: string | null; estimateStatus?: string | null
  estimatedDeliveryStart?: string | null; estimatedDeliveryEnd?: string | null; splitShipment: boolean; promisedAt?: string | null
  promised?: DeliveryEstimate | null; shipments: ShipmentDetail[]
}
export interface EstimateItem { sku: string; quantity: number }

export const shippingApi = {
  serviceability: (pincode: string, shippingMethod?: ShippingMethod) => d(api.post<ServiceabilityResult>('/api/shipping/serviceability', { pincode, shippingMethod })),
  estimate: (pincode: string, items: EstimateItem[], shippingMethod?: ShippingMethod) => d(api.post<DeliveryEstimate>('/api/shipping/estimate', { pincode, items, shippingMethod })),
  productEstimate: (productId: string, pincode: string, sku?: string, quantity = 1) =>
    d(api.post<DeliveryEstimate>(`/api/shipping/products/${encodeURIComponent(productId)}/delivery-estimate`, { pincode, sku, quantity })),
  orderEstimate: (orderId: string) => d(api.post<DeliveryEstimate>(`/api/shipping/orders/${orderId}/estimate`, {})),
  deliveryDetails: (orderId: string) => d(api.get<DeliveryDetails>(`/api/shipping/orders/${orderId}/delivery-details`)),
}

/** Same rule as the backend: six digits, the first one 1-9. */
export const PINCODE_PATTERN = /^[1-9][0-9]{5}$/
export function pincodeError(value: string): string | null {
  const v = value.trim()
  if (!v) return 'Enter a 6-digit pincode'
  if (!/^[0-9]+$/.test(v)) return 'A pincode has digits only'
  if (v.length !== 6) return 'A pincode has exactly 6 digits'
  if (!PINCODE_PATTERN.test(v)) return 'A pincode cannot start with 0'
  return null
}

/** "2026-12-22" is a calendar date with no time zone: build it in local time so it never shifts a day. */
export function parseLocalDate(iso: string): Date {
  const [y, m, day] = iso.split('-').map(Number)
  return new Date(y, m - 1, day)
}
const fmt = new Intl.DateTimeFormat('en-IN', { weekday: 'short', day: 'numeric', month: 'short' })
export function formatDeliveryDate(iso?: string | null): string { return iso ? fmt.format(parseLocalDate(iso)) : '' }
export function formatDeliveryWindow(start?: string | null, end?: string | null): string {
  if (!start && !end) return ''
  if (!start || !end || start === end) return formatDeliveryDate(end ?? start)
  return `${formatDeliveryDate(start)} – ${formatDeliveryDate(end)}`
}
