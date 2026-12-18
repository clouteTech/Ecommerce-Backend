import { api } from './apiClient'
import type { BankView, DocType, KycDoc, KycView, SellerDetail, SellerList, SellerProfile, SellerStats } from '../types/sellers'

const d = <T,>(p: Promise<{ data: T }>) => p.then((r) => r.data)

/** Fetches a protected document with the bearer token and opens it in a new tab (a plain link could not send the token). */
export async function openDocument(path: string) {
  const r = await api.get<Blob>(path, { responseType: 'blob' })
  const url = URL.createObjectURL(r.data)
  window.open(url, '_blank', 'noopener')
  setTimeout(() => URL.revokeObjectURL(url), 60_000)
}

export const sellerApi = {
  // seller
  profile: () => d(api.get<KycView>('/api/seller/profile')),
  createProfile: (businessName: string) => d(api.post<SellerProfile>('/api/seller/profile', { businessName })),
  upload: (documentType: DocType, file: File) => {
    const f = new FormData(); f.append('documentType', documentType); f.append('file', file)
    return d(api.post<KycDoc>('/api/seller/kyc/documents', f, { headers: { 'Content-Type': 'multipart/form-data' } }))
  },
  removeDoc: (id: string) => api.delete(`/api/seller/kyc/documents/${id}`),
  saveBank: (b: { accountHolder: string; bankName: string; ifsc: string; accountNumber: string }) => d(api.put<BankView>('/api/seller/bank-account', b)),
  submit: () => d(api.post<SellerProfile>('/api/seller/kyc/submit')),
  // admin
  list: (params: { q: string; status: string; page: number; size: number }) => d(api.get<SellerList>('/api/admin/sellers', { params })),
  stats: () => d(api.get<SellerStats>('/api/admin/sellers/stats')),
  detail: (id: string) => d(api.get<SellerDetail>(`/api/admin/sellers/${id}`)),
  decide: (id: string, b: { decision: 'APPROVED' | 'REJECTED' | 'RESUBMIT'; remarks?: string; rejectedDocumentIds?: string[] }) => d(api.post<SellerProfile>(`/api/admin/sellers/${id}/decision`, b)),
  setActive: (id: string, b: { active: boolean; reason: string }) => d(api.post<SellerProfile>(`/api/admin/sellers/${id}/active`, b)),
}
