import { useState } from 'react'
import { NavLink, Outlet, useLocation, useNavigate } from 'react-router-dom'
import { useAppDispatch, useAppSelector } from '../store'
import { clearSession } from '../store/authSlice'
import { authApi } from '../services/authApi'
import { setAccessToken } from '../services/apiClient'
import { Alert, Badge } from '../components/ui'
import { roleLabel } from '../utils/roles'
import { navFor, requiredFor } from '../routes/nav'
import { usePermissions } from '../hooks/usePermissions'

/** Sidebar shell shared by the four role portals; the menu comes from the signed-in user's role. */
export default function PortalLayout() {
  const user = useAppSelector((s) => s.auth.user)!
  const dispatch = useAppDispatch()
  const navigate = useNavigate()
  const [open, setOpen] = useState(false)
  const access = usePermissions()
  const { pathname } = useLocation()
  const allowed = (anyOf?: string[]) => !anyOf || anyOf.some(access.can)
  const needed = requiredFor(user.userType, pathname)

  async function logout() {
    try { await authApi.logout() } finally {
      setAccessToken(null)
      dispatch(clearSession())
      navigate('/login', { replace: true })
    }
  }

  return (
    <div className="flex min-h-screen bg-slate-100">
      <aside className={`fixed inset-y-0 left-0 z-30 w-64 transform bg-slate-900 text-slate-200 transition md:static md:translate-x-0 ${open ? 'translate-x-0' : '-translate-x-full'}`}>
        <div className="px-5 py-4 text-xl font-bold text-white">MarketHub</div>
        <nav aria-label="Main" className="space-y-1 px-3">
          {navFor(user.userType).filter((i) => allowed(i.anyOf)).map((i) => (
            <NavLink key={i.to} to={i.to} end={i.end} onClick={() => setOpen(false)}
              className={({ isActive }) => `block rounded-lg px-3 py-2 text-sm font-medium ${isActive ? 'bg-indigo-600 text-white' : 'hover:bg-slate-800'}`}>
              {i.label}
            </NavLink>
          ))}
        </nav>
      </aside>
      {open && <div className="fixed inset-0 z-20 bg-black/40 md:hidden" onClick={() => setOpen(false)} aria-hidden />}
      <div className="flex min-w-0 flex-1 flex-col">
        <header className="flex items-center justify-between border-b border-slate-200 bg-white px-4 py-3">
          <button className="rounded p-2 md:hidden" aria-label="Open menu" onClick={() => setOpen(true)}>&#9776;</button>
          <div className="ml-auto flex items-center gap-3">
            <div className="text-right text-sm leading-tight">
              <div className="font-semibold text-slate-900">{user.username}</div>
              <div className="text-xs text-slate-500">{user.email}</div>
            </div>
            <Badge tone="indigo">{roleLabel(user.userType)}</Badge>
            <button onClick={logout} className="rounded-lg border border-slate-300 px-3 py-1.5 text-sm font-medium hover:bg-slate-50">Sign out</button>
          </div>
        </header>
        <main className="flex-1 p-4 md:p-6">{needed && access.isSuccess && !allowed(needed)
            ? <Alert>You do not have permission to open this page. Ask a Super Admin for {needed.join(' or ')}.</Alert>
            : <Outlet />}</main>
      </div>
    </div>
  )
}