import { api } from './apiClient'

const d = <T,>(p: Promise<{ data: T }>) => p.then((r) => r.data)
export interface StockItem { id: string; sellerId: string; productId: string; sku: string; warehouseCode: string; onHand: number; reserved: number; available: number; lowStockThreshold: number; lowStock: boolean; updatedAt: string }
export interface StockPage<T> { items: T[]; page: number; size: number; total: number; totalPages: number }
export interface Movement { id: string; itemId: string; sku: string; type: string; quantity: number; reference: string; createdAt: string }
export type StockSummary = { skus: number; unitsOnHand: number; unitsReserved: number; lowStock: number; outOfStock: number; activeReservations: number }
export interface ListParams { q: string; warehouse: string; lowOnly: boolean; page: number; size: number }

/** scope: 'seller' = own stock with write access, 'admin' = platform-wide read-only monitoring. */
export const inventoryApi = (scope: 'seller' | 'admin') => {
  const base = `/api/${scope}/inventory`
  return {
    list: (params: ListParams) => d(api.get<StockPage<StockItem>>(base, { params })),
    warehouses: () => d(api.get<string[]>(`${base}/warehouses`)),
    summary: () => d(api.get<StockSummary>(`${base}/summary`)),
    movements: (params: { itemId?: string; type?: string; page: number; size: number }) => d(api.get<StockPage<Movement>>(`${base}/movements`, { params })),
  }
}
export const sellerStock = {
  receive: (b: { sku: string; warehouse?: string; quantity: number; reference?: string }) => d(api.post<StockItem>('/api/seller/inventory/receive', b)),
  adjust: (id: string, b: { delta: number; reason: string }) => d(api.post<StockItem>(`/api/seller/inventory/${id}/adjust`, b)),
  threshold: (id: string, threshold: number) => d(api.put<StockItem>(`/api/seller/inventory/${id}/threshold`, { threshold })),
}
export const availability = (skus: string[]) => d(api.get<Record<string, { available: number; inStock: boolean }>>('/api/catalog/availability', { params: { skus: skus.join(',') } }))
