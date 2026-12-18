import axios, { AxiosError, type InternalAxiosRequestConfig } from 'axios'

// Access token lives in memory only. The refresh token is an HttpOnly cookie set by the
// gateway, so JavaScript (and localStorage) never sees it.
let accessToken: string | null = null
export const setAccessToken = (t: string | null) => { accessToken = t }
export const getAccessToken = () => accessToken

let onAuthFailure: () => void = () => {}
export const setAuthFailureHandler = (fn: () => void) => { onAuthFailure = fn }

export const api = axios.create({
  baseURL: import.meta.env.VITE_API_BASE_URL ?? 'http://localhost:8090',
  withCredentials: true,
  headers: { 'X-Requested-With': 'XMLHttpRequest' }, // required by cookie endpoints (CSRF defence)
})

api.interceptors.request.use((cfg: InternalAxiosRequestConfig) => {
  if (accessToken) cfg.headers.Authorization = `Bearer ${accessToken}`
  return cfg
})

let refreshing: Promise<string> | null = null

api.interceptors.response.use(
  (r) => r,
  async (error: AxiosError) => {
    const original = error.config as (InternalAxiosRequestConfig & { _retry?: boolean }) | undefined
    const isRefreshCall = original?.url?.includes('/api/auth/refresh')
    if (error.response?.status === 401 && original && !original._retry && !isRefreshCall) {
      original._retry = true
      try {
        refreshing ??= api
          .post<{ accessToken: string }>('/api/auth/refresh')
          .then((r) => r.data.accessToken)
          .finally(() => { refreshing = null })
        setAccessToken(await refreshing)
        return api(original)
      } catch {
        setAccessToken(null)
        onAuthFailure() // refresh token invalid/expired -> logout
      }
    }
    return Promise.reject(error)
  },
)

export interface ApiError { status: number; code: string; message: string; fieldErrors?: Record<string, string> }
export function toApiError(e: unknown): ApiError {
  if (axios.isAxiosError(e)) {
    const d = e.response?.data as Partial<ApiError> | undefined
    return { status: e.response?.status ?? 0, code: d?.code ?? 'NETWORK_ERROR', message: d?.message ?? e.message, fieldErrors: d?.fieldErrors }
  }
  return { status: 0, code: 'UNKNOWN', message: String(e) }
}

