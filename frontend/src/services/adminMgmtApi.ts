import axios from 'axios'
import { api } from './apiClient'
import type { AdminDetail, AdminList, AdminMe, AdminProfile, AdminStats, AdminAssignment, InvitationInfo, MfaSetup } from '../types/admins'

const d = <T,>(p: Promise<{ data: T }>) => p.then((r) => r.data)
// Public invitation calls must not send (or try to refresh) any session: a plain axios instance on the same origin base URL.
const pub = axios.create({ baseURL: api.defaults.baseURL, headers: { 'Content-Type': 'application/json' } })

export const adminMgmtApi = {
  list: (params: { q: string; status: string; page: number; size: number }) => d(api.get<AdminList>('/api/super-admin/admins', { params })),
  stats: () => d(api.get<AdminStats>('/api/super-admin/admins/stats')),
  detail: (id: string) => d(api.get<AdminDetail>(`/api/super-admin/admins/${id}`)),
  create: (b: { fullName: string; username: string; email: string; phone?: string }, idempotencyKey: string) =>
    d(api.post<AdminProfile>('/api/super-admin/admins', b, { headers: { 'Idempotency-Key': idempotencyKey } })),
  rename: (id: string, b: { fullName: string; version: number }) => d(api.put<AdminProfile>(`/api/super-admin/admins/${id}`, b)),
  setStatus: (id: string, b: { status: 'ACTIVE' | 'SUSPENDED'; reason: string }) => d(api.patch<AdminProfile>(`/api/super-admin/admins/${id}/status`, b)),
  resend: (id: string) => api.post(`/api/super-admin/admins/${id}/resend-invitation`),
  assign: (id: string, b: { scopeType: string; scopeValue: string }) => d(api.post<AdminAssignment>(`/api/super-admin/admins/${id}/assignments`, b)),
  revoke: (id: string, aid: string) => api.delete(`/api/super-admin/admins/${id}/assignments/${aid}`),
  me: () => d(api.get<AdminMe>('/api/admin/me')),
  validateInvite: (token: string) => d(pub.post<InvitationInfo>('/api/invitations/validate', { token })),
  acceptInvite: (token: string, password: string) => d(pub.post<MfaSetup>('/api/invitations/accept', { token, password })),
  confirmInvite: (token: string, code: string) => d(pub.post<{ status: string }>('/api/invitations/confirm-mfa', { token, code })),
}