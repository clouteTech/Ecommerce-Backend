import { Navigate, Outlet, useLocation } from 'react-router-dom'
import { useAppSelector } from '../store'
import { Spinner } from '../components/ui'
import type { UserType } from '../types/auth'

/** Frontend gate only (UX). The API Gateway and each service enforce the real authorization. */
export default function ProtectedRoute({ allow }: { allow?: UserType[] }) {
  const { user, ready } = useAppSelector((s) => s.auth)
  const loc = useLocation()
  if (!ready) return <Spinner label="Checking your session" />
  if (!user) return <Navigate to="/login" replace state={{ from: loc.pathname }} />
  if (allow && !allow.includes(user.userType)) return <Navigate to="/unauthorized" replace />
  return <Outlet />
}