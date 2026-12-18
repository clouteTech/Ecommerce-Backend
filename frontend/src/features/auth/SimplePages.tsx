import { Link } from 'react-router-dom'
import AuthLayout from '../../layouts/AuthLayout'
import { useAppSelector } from '../../store'
import { homeFor } from '../../utils/roles'

export function UnauthorizedPage() {
  const user = useAppSelector((s) => s.auth.user)
  return (
    <AuthLayout title="Access denied" subtitle="Your account type cannot open this page.">
      <Link className="text-indigo-600 hover:underline" to={user ? homeFor(user.userType) : '/login'}>Go to my dashboard</Link>
    </AuthLayout>
  )
}

export function NotFoundPage() {
  return (
    <AuthLayout title="Page not found" subtitle="The page you are looking for does not exist.">
      <Link className="text-indigo-600 hover:underline" to="/">Back to home</Link>
    </AuthLayout>
  )
}

export function HomePage() {
  const user = useAppSelector((s) => s.auth.user)
  return (
    <div className="flex min-h-screen flex-col items-center justify-center gap-4 bg-slate-50 p-6 text-center">
      <h1 className="text-4xl font-bold text-indigo-600">MarketHub</h1>
      <p className="max-w-md text-slate-600">Multi-vendor marketplace. The product catalogue arrives with the Catalogue module.</p>
      <div className="flex gap-3">
        {user ? <Link to={homeFor(user.userType)} className="rounded-lg bg-indigo-600 px-5 py-2.5 font-semibold text-white">My dashboard</Link> : <>
          <Link to="/login" className="rounded-lg bg-indigo-600 px-5 py-2.5 font-semibold text-white">Sign in</Link>
          <Link to="/register" className="rounded-lg border border-slate-300 bg-white px-5 py-2.5 font-semibold text-slate-700">Register</Link></>}
      </div>
    </div>
  )
}