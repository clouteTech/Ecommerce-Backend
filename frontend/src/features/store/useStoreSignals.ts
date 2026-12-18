import { useEffect } from 'react'
import { useLocation } from 'react-router-dom'
import { useQuery } from '@tanstack/react-query'
import { api } from '../../services/apiClient'
import { guestApi } from '../../services/guestApi'
import { useAppSelector } from '../../store'

export interface PublicConfig { settings: Record<string, string>; flags: Record<string, boolean> }

/** Public platform configuration (site name, announcement, feature flags). Falls back to safe defaults if the service is down. */
export function usePublicConfig() {
  const q = useQuery({ queryKey: ['public-config'], queryFn: () => api.get<PublicConfig>('/api/config/public').then((r) => r.data), staleTime: 60_000, retry: false })
  return { settings: q.data?.settings ?? {}, flags: q.data?.flags ?? {} }
}

/** Visitors: record page views. Signed-in customers: attach the earlier anonymous history once. */
export function useGuestTracking() {
  const { pathname, search } = useLocation(); const user = useAppSelector((s) => s.auth.user)
  useEffect(() => {
    if (user) { if (user.userType === 'CUSTOMER') void guestApi.convert(); return }
    void guestApi.track('PAGE_VIEW', pathname)
    const sp = new URLSearchParams(search); const q = sp.get('q'); if (q) void guestApi.track('SEARCH', q.slice(0, 120))
    const m = pathname.match(/^\/shop\/products\/([^/]+)$/); if (m) void guestApi.track('PRODUCT_VIEW', m[1])
    const c = sp.get('categoryId'); if (c) void guestApi.track('CATEGORY_VIEW', c)
  }, [pathname, search, user])
}
