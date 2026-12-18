import type { ReactNode } from 'react'
import { usePermissions } from '../hooks/usePermissions'

/** Renders children only when the user holds the permission. */
export default function Can({ permission, children, fallback = null }: { permission: string; children: ReactNode; fallback?: ReactNode }) {
  const { can, isLoading } = usePermissions()
  if (isLoading) return null
  return <>{can(permission) ? children : fallback}</>
}