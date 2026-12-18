import { api } from './apiClient'

const d = <T,>(p: Promise<{ data: T }>) => p.then((r) => r.data)
export interface Paged<T> { items: T[]; page: number; size: number; total: number; totalPages: number }
export interface Rule { id: string; scopeType: 'GLOBAL' | 'SELLER'; scopeValue?: string | null; ratePercent: number; status: 'ACTIVE' | 'INACTIVE'; createdAt: string }
export interface Commission { id: string; sellerId: string; orderId: string; orderItemId: string; grossAmount: number; commissionRate: number; commissionAmount: number; netAmount: number; status: string; createdAt: string; settlementId?: string | null; orderNumber: string; sku: string; refundedAmount: number; commissionReversed: number }
export interface Settlement { id: string; sellerId: string; periodStart: string; periodEnd: string; grossTotal: number; commissionTotal: number; refundTotal: number; netPayable: number; status: 'DRAFT' | 'APPROVED' | 'PAID' | 'VOID'; createdAt: string; approvedAt?: string | null }
export interface Payout { id: string; settlementId: string; sellerId: string; amount: number; bankRef?: string | null; status: string; createdAt: string; paidAt?: string | null }
export interface SettlementView { settlement: Settlement; commissions: Commission[]; payout?: Payout | null }
export interface RunResult { newCommissions: number; refundsApplied: number; settlements: Settlement[] }
export interface FinanceReport { commissionEarned: number; grossDelivered: number; refundsApplied: number; payablePending: number; paidOut: number; settlementsByStatus: Record<string, number>; bySeller: { sellerId: string; gross: number; commission: number; refunds: number }[] }
export interface SellerSummary { rate: number; earnedNotSettled: number; grossDelivered: number; commissionPaid: number; refunds: number; awaitingPayout: number; paidOut: number }

export const financeApi = {
  rules: () => d(api.get<Rule[]>('/api/admin/finance/rules')),
  createRule: (b: { scopeType: string; scopeValue?: string; ratePercent: number }) => d(api.post<Rule>('/api/admin/finance/rules', b)),
  ruleStatus: (id: string, status: string) => d(api.put<Rule>(`/api/admin/finance/rules/${id}/status`, { status })),
  run: (periodStart: string, periodEnd: string) => d(api.post<RunResult>('/api/admin/finance/settlements/run', { periodStart, periodEnd })),
  settlements: (params: { status: string; page: number }) => d(api.get<Paged<Settlement>>('/api/admin/finance/settlements', { params: { status: params.status || undefined, page: params.page, size: 10 } })),
  settlement: (id: string) => d(api.get<SettlementView>(`/api/admin/finance/settlements/${id}`)),
  approve: (id: string) => d(api.post<SettlementView>(`/api/admin/finance/settlements/${id}/approve`)),
  pay: (id: string, bankRef: string) => d(api.post<SettlementView>(`/api/admin/finance/settlements/${id}/pay`, { bankRef })),
  voidIt: (id: string) => d(api.post<SettlementView>(`/api/admin/finance/settlements/${id}/void`)),
  commissions: (page: number) => d(api.get<Paged<Commission>>('/api/admin/finance/commissions', { params: { page, size: 12 } })),
  payouts: (page: number) => d(api.get<Paged<Payout>>('/api/admin/finance/payouts', { params: { page, size: 12 } })),
  report: () => d(api.get<FinanceReport>('/api/admin/finance/report')),
  // seller
  sellerSummary: () => d(api.get<SellerSummary>('/api/seller/finance/summary')),
  sellerCommissions: (page: number) => d(api.get<Paged<Commission>>('/api/seller/finance/commissions', { params: { page, size: 10 } })),
  sellerSettlements: (page: number) => d(api.get<Paged<Settlement>>('/api/seller/finance/settlements', { params: { page, size: 10 } })),
  sellerSettlement: (id: string) => d(api.get<SettlementView>(`/api/seller/finance/settlements/${id}`)),
  sellerPayouts: (page: number) => d(api.get<Paged<Payout>>('/api/seller/finance/payouts', { params: { page, size: 10 } })),
}
