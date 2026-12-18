import { useState, type FormEvent, type ReactNode } from 'react'
import { Link, useNavigate } from 'react-router-dom'
import { useQuery } from '@tanstack/react-query'
import { catalogApi } from '../services/catalogApi'
import { useAppSelector } from '../store'
import { homeFor } from '../utils/roles'
import { cartApi } from '../services/cartApi'
import { guestCart } from '../services/guestApi'
import { NotificationBell } from '../features/notifications/NotificationPages'
import { useGuestTracking, usePublicConfig } from '../features/store/useStoreSignals'
import { ContentLinks } from '../features/content/ContentPages'

/** Public storefront shell used by guests and customers. */
export default function StoreLayout({ children }: { children: ReactNode }) {
  const user = useAppSelector((s) => s.auth.user)
  const nav = useNavigate(); const [q, setQ] = useState('')
  useGuestTracking(); const { settings, flags } = usePublicConfig()
  const cats = useQuery({ queryKey: ['categories'], queryFn: catalogApi.categories, staleTime: 5 * 60_000 })
  const cart = useQuery({ queryKey: ['cart'], queryFn: cartApi.get, enabled: user?.userType === 'CUSTOMER', staleTime: 30_000 })
  const guest = useQuery({ queryKey: ['guest-cart'], queryFn: guestCart.get, enabled: !user, staleTime: 30_000, retry: false })
  const roots = (cats.data ?? []).filter((c) => !c.parentId)
  const search = (e: FormEvent) => { e.preventDefault(); nav(`/shop?q=${encodeURIComponent(q.trim())}`) }
  return (
    <div className="flex min-h-screen flex-col bg-slate-50">
      {flags.maintenance_banner && <div role="alert" className="bg-amber-100 px-4 py-2 text-center text-sm text-amber-900">We are doing scheduled maintenance. Some things may be slow or unavailable.</div>}
      {settings['site.announcement'] && <div role="status" className="bg-indigo-600 px-4 py-2 text-center text-sm text-white">{settings['site.announcement']}</div>}
      <header className="border-b border-slate-200 bg-white">
        <div className="mx-auto flex max-w-6xl flex-wrap items-center gap-3 px-4 py-3">
          <Link to="/" className="text-xl font-bold text-indigo-600">{settings['site.name'] || 'MarketHub'}</Link>
          <form onSubmit={search} role="search" className="order-last flex w-full gap-2 sm:order-none sm:w-auto sm:flex-1">
            <input aria-label="Search products" value={q} onChange={(e) => setQ(e.target.value)} placeholder="Search products" className="w-full rounded-lg border border-slate-300 px-3 py-2 text-sm focus:border-indigo-500 focus:outline-none focus:ring-1 focus:ring-indigo-500" />
            <button className="rounded-lg bg-indigo-600 px-4 py-2 text-sm font-semibold text-white">Search</button>
          </form>
          <div className="ml-auto flex items-center gap-3 text-sm">
            {user?.userType === 'CUSTOMER' && <Link to="/cart" className="font-medium text-slate-700 hover:text-indigo-600" aria-label={`Cart, ${cart.data?.itemCount ?? 0} items`}>Cart ({cart.data?.itemCount ?? 0})</Link>}
            {user?.userType === 'CUSTOMER' && <Link to="/orders" className="font-medium text-slate-700 hover:text-indigo-600">Orders</Link>}
            {!user && <Link to="/guest-cart" className="font-medium text-slate-700 hover:text-indigo-600" aria-label={`Cart, ${guest.data?.itemCount ?? 0} items`}>Cart ({guest.data?.itemCount ?? 0})</Link>}
            <NotificationBell />
            {user ? <Link to={homeFor(user.userType)} className="rounded-lg bg-indigo-600 px-3 py-2 font-semibold text-white">My dashboard</Link> : <>
              <Link to="/login" className="font-medium text-slate-700 hover:text-indigo-600">Sign in</Link>
              <Link to="/register" className="rounded-lg border border-slate-300 px-3 py-2 font-medium text-slate-700">Register</Link></>}
          </div>
        </div>
        <nav aria-label="Categories" className="border-t border-slate-100">
          <div className="mx-auto flex max-w-6xl gap-4 overflow-x-auto px-4 py-2 text-sm">
            <Link to="/shop" className="whitespace-nowrap font-medium text-slate-700 hover:text-indigo-600">All products</Link>
            {roots.map((c) => <Link key={c.id} to={`/shop?categoryId=${c.id}`} className="whitespace-nowrap text-slate-600 hover:text-indigo-600">{c.name}</Link>)}
          </div>
        </nav>
      </header>
      <main className="mx-auto w-full max-w-6xl flex-1 px-4 py-6">{children}</main>
      <footer className="border-t border-slate-200 bg-white py-4 text-center text-xs text-slate-500"><ContentLinks />MarketHub multi-vendor marketplace</footer>
    </div>
  )
}
