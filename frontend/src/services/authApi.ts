import { api, setAccessToken } from './apiClient'
import type { AuthResponse, ChallengeResponse, SessionView, User } from '../types/auth'

export interface RegisterInput { username: string; email: string; phone?: string; password: string; userType: 'CUSTOMER' | 'SELLER'; fullName: string }

export const authApi = {
  register: (b: RegisterInput) => api.post<ChallengeResponse>('/api/auth/register', b).then((r) => r.data),
  verifyOtp: (challengeId: string, otp: string) => api.post('/api/auth/verify-otp', { challengeId, otp }),
  login: (identifier: string, password: string) => api.post<AuthResponse>('/api/auth/login', { identifier, password }).then((r) => r.data),
  verifyMfa: (challengeId: string, code: string) => api.post<AuthResponse>('/api/auth/mfa/verify', { challengeId, code }).then((r) => r.data),
  forgotPassword: (email: string) => api.post<ChallengeResponse>('/api/auth/forgot-password', { email }).then((r) => r.data),
  resetPassword: (challengeId: string, otp: string, newPassword: string) => api.post('/api/auth/reset-password', { challengeId, otp, newPassword }),
  logout: () => api.post('/api/auth/logout'),
  me: () => api.get<User>('/api/auth/me').then((r) => r.data),
  sessions: () => api.get<SessionView[]>('/api/auth/sessions').then((r) => r.data),
  revokeSession: (id: string) => api.delete(`/api/auth/sessions/${id}`),
}

// The refresh token is rotated on every use, so only ONE restore call may ever be in flight
// (React StrictMode runs effects twice in development; a second call would look like token theft).
let restoring: Promise<AuthResponse | null> | null = null
export function restoreSession(): Promise<AuthResponse | null> {
  restoring ??= api
    .post<AuthResponse>('/api/auth/refresh')
    .then((r) => { setAccessToken(r.data.accessToken ?? null); return r.data })
    .catch(() => null)
  return restoring
}
export function resetRestore() { restoring = null }