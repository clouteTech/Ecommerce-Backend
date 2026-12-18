import { api } from './apiClient'

const d = <T,>(p: Promise<{ data: T }>) => p.then((r) => r.data)
export interface Page<T> { items: T[]; page: number; size: number; total: number; totalPages: number }
export interface Coupon { id: string; code: string; description: string; discountType: 'PERCENT' | 'FIXED'; discountValue: number; minOrderAmount: number; maxDiscount?: number | null; usageLimit?: number | null; usedCount: number; perUserLimit: number; validFrom: string; validTo: string; categoryId?: string | null; sellerId?: string | null; restrictedUserId?: string | null; status: 'ACTIVE' | 'INACTIVE' }
export interface Promotion { id: string; name: string; kind: 'DISCOUNT' | 'OFFER' | 'CAMPAIGN'; discountType: 'PERCENT' | 'FIXED'; discountValue: number; scopeType: string; scopeValue?: string | null; startsAt: string; endsAt: string; status: 'ACTIVE' | 'INACTIVE' }
export interface PriceChange { id: string; sku: string; sellerId: string; oldPrice?: number | null; newPrice: number; changedBy: string; createdAt: string }
export interface PricingReport { coupons: { code: string; status: string; redemptions: number; usageLimit?: number | null; discountGiven: number }[]; totalRedemptions: number; totalDiscountGiven: number; livePromotions: number }
export interface CouponInput { code: string; description: string; discountType: string; discountValue: number; minOrderAmount?: number; maxDiscount?: number; usageLimit?: number; perUserLimit?: number; validFrom: string; validTo: string; categoryId?: string; sellerId?: string; restrictedUserId?: string }
export interface PromotionInput { name: string; kind: string; discountType: string; discountValue: number; scopeType: string; scopeValue?: string; startsAt: string; endsAt: string }

export const pricingApi = {
  liveOffers: () => d(api.get<{ id: string; name: string; kind: string; discountType: string; discountValue: number; endsAt: string }[]>('/api/catalog/promotions')),
  coupons: (page: number) => d(api.get<Page<Coupon>>('/api/admin/pricing/coupons', { params: { page, size: 10 } })),
  createCoupon: (b: CouponInput) => d(api.post<Coupon>('/api/admin/pricing/coupons', b)),
  updateCoupon: (id: string, b: { status?: string; validTo?: string; usageLimit?: number }) => d(api.put<Coupon>(`/api/admin/pricing/coupons/${id}`, b)),
  promotions: (page: number) => d(api.get<Page<Promotion>>('/api/admin/pricing/promotions', { params: { page, size: 10 } })),
  createPromotion: (b: PromotionInput) => d(api.post<Promotion>('/api/admin/pricing/promotions', b)),
  setPromotionStatus: (id: string, status: string) => d(api.put<Promotion>(`/api/admin/pricing/promotions/${id}/status`, { status })),
  history: (scope: 'admin' | 'seller', sku: string, page: number) => d(api.get<Page<PriceChange>>(`/api/${scope}/pricing/price-history`, { params: { sku: sku || undefined, page, size: 15 } })),
  report: () => d(api.get<PricingReport>('/api/admin/pricing/report')),
}
