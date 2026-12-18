import { useQuery } from '@tanstack/react-query'
import { adminApi } from '../services/adminApi'
import { useAppSelector } from '../store'

/** Permission set of the signed-in user (from the Authorization Service). The UI hides what the user cannot do;
 *  the backend still enforces every call. */
export function usePermissions() {
  const user = useAppSelector((s) => s.auth.user)
  const q = useQuery({ queryKey: ['authz-me', user?.id], queryFn: adminApi.myAccess, enabled: !!user, staleTime: 10_000, refetchInterval: 30_000 }) // role changes show up without signing in again
  const set = new Set(q.data?.permissions ?? [])
  return { ...q, can: (p: string) => set.has(p), permissions: q.data?.permissions ?? [], roles: q.data?.roles ?? [] }
}