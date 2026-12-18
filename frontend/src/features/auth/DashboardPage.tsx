import { useQuery } from '@tanstack/react-query'
import { Alert, Badge, Card, Spinner } from '../../components/ui'
import { authApi } from '../../services/authApi'
import { useAppSelector } from '../../store'
import { roleLabel } from '../../utils/roles'
import { toApiError } from '../../services/apiClient'
import { usePermissions } from '../../hooks/usePermissions'
import { adminMgmtApi } from '../../services/adminMgmtApi'
import { sellerApi } from '../../services/sellerApi'
import { sellerTone } from '../seller/KycPage'
import { portalBase } from '../admin/SellersPage'
import { Link } from 'react-router-dom'
import Can from '../../components/Can'

function SuperAdminWidgets() {
  const s = useQuery({ queryKey: ['admin-stats'], queryFn: adminMgmtApi.stats })
  if (s.isLoading) return <Spinner />
  if (s.error || !s.data) return <Alert>{toApiError(s.error).message}</Alert>
  const tiles = [['Active admins', s.data.active], ['Invited (not yet accepted)', s.data.invited], ['Suspended', s.data.suspended], ['Open invitations', s.data.pendingInvitations]] as const
  return (
    <div className="space-y-4">
      <div className="grid gap-4 sm:grid-cols-2 lg:grid-cols-4">
        {tiles.map(([label, n]) => <Card key={label}><p className="text-3xl font-bold text-slate-900">{n}</p><p className="text-xs text-slate-500">{label}</p></Card>)}
      </div>
      <Card title="Recent admin activity">
        {s.data.recentActivity.length === 0 ? <p className="text-sm text-slate-500">Nothing yet.</p> : (
          <ul className="divide-y text-sm">{s.data.recentActivity.map((h) => (
            <li key={h.id} className="flex justify-between py-2"><span>{h.fromStatus ? `${h.fromStatus} → ${h.toStatus}` : h.toStatus} <span className="text-slate-500">· {h.reason}</span></span><span className="text-xs text-slate-400">{new Date(h.createdAt).toLocaleString()}</span></li>))}</ul>)}
        <Link to="/super-admin/admins" className="mt-3 inline-block text-sm text-indigo-600 hover:underline">Manage admins</Link>
      </Card>
    </div>
  )
}

function SellerReviewTile() {
  const st = useQuery({ queryKey: ['seller-stats'], queryFn: sellerApi.stats })
  const base = portalBase(window.location.pathname)
  return (
    <Card title="Seller KYC queue">
      {st.isLoading ? <Spinner /> : st.error || !st.data ? <Alert>{toApiError(st.error).message}</Alert> : (
        <div className="flex items-end justify-between"><div><p className="text-3xl font-bold text-slate-900">{st.data.under_review}</p><p className="text-xs text-slate-500">awaiting review · {st.data.approved} approved</p></div>
          <Link to={`${base}/sellers`} className="text-sm text-indigo-600 hover:underline">Open queue</Link></div>)}
    </Card>
  )
}

function SellerWidgets() {
  const k = useQuery({ queryKey: ['seller-kyc'], queryFn: sellerApi.profile, retry: false })
  if (k.isLoading) return <Spinner />
  const none = (k.error as { response?: { status?: number } } | null)?.response?.status === 404
  return (
    <Card title="Seller onboarding">
      {none ? <p className="text-sm text-slate-600">Create your seller profile to start selling. <Link to="/seller/kyc" className="text-indigo-600 hover:underline">Start now</Link></p>
        : k.error || !k.data ? <Alert>{toApiError(k.error).message}</Alert> : (
          <div className="space-y-1 text-sm"><p><span className="font-medium">{k.data.profile.businessName}</span> <span className="font-mono text-xs text-slate-400">{k.data.profile.sellerCode}</span></p>
            <p>Status: <Badge tone={sellerTone(k.data.profile.status)}>{k.data.profile.status}</Badge></p>
            {k.data.missing.length > 0 && <p className="text-slate-500">Still needed: {k.data.missing.join(', ')}</p>}
            <Link to="/seller/kyc" className="inline-block text-indigo-600 hover:underline">Open profile and KYC</Link></div>)}
    </Card>
  )
}

function AdminWidgets() {
  const m = useQuery({ queryKey: ['admin-me'], queryFn: adminMgmtApi.me })
  if (m.isLoading) return <Spinner />
  if (m.error || !m.data) return <Alert>{toApiError(m.error).message}</Alert>
  const active = m.data.assignments
  return (
    <Card title="My responsibilities">
      <p className="text-sm text-slate-600">Admin code <span className="font-mono">{m.data.profile.adminCode}</span> · <Badge tone="green">{m.data.profile.status}</Badge></p>
      {active.length === 0 ? <p className="mt-2 text-sm text-slate-500">No scope has been assigned to you.</p> : (
        <ul className="mt-2 space-y-1 text-sm">{active.map((a) => <li key={a.id}><Badge tone="indigo">{a.scopeType}</Badge> <span className="ml-1 font-mono text-xs">{a.scopeValue}</span></li>)}</ul>)}
    </Card>
  )
}

/** Role dashboard home. Shows live account data from the Identity API; business widgets are added with each module. */
export default function DashboardPage() {
  const user = useAppSelector((s) => s.auth.user)!
  const me = useQuery({ queryKey: ['me'], queryFn: authApi.me })
  const access = usePermissions()
  const sessions = useQuery({ queryKey: ['sessions'], queryFn: authApi.sessions })

  return (
    <div className="space-y-5">
      <div>
        <h1 className="text-2xl font-bold text-slate-900">{roleLabel(user.userType)} dashboard</h1>
        <p className="text-sm text-slate-500">Signed in as {user.username}</p>
      </div>
      {user.userType === 'SUPER_ADMIN' && <SuperAdminWidgets />}
      {user.userType === 'ADMIN' && <AdminWidgets />}
      {(user.userType === 'ADMIN' || user.userType === 'SUPER_ADMIN') && <Can permission="APPROVE_SELLER_KYC"><SellerReviewTile /></Can>}
      {user.userType === 'SELLER' && <SellerWidgets />}
      {me.isLoading ? <Spinner /> : me.error ? <Alert>{toApiError(me.error).message}</Alert> : (
        <div className="grid gap-4 md:grid-cols-3">
          <Card title="Account">
            <dl className="space-y-1 text-sm">
              <div className="flex justify-between"><dt className="text-slate-500">Username</dt><dd>{me.data?.username}</dd></div>
              <div className="flex justify-between"><dt className="text-slate-500">Email</dt><dd>{me.data?.email}</dd></div>
              <div className="flex justify-between"><dt className="text-slate-500">Status</dt><dd><Badge tone="green">{me.data?.status}</Badge></dd></div>
            </dl>
          </Card>
          <Card title="Active sessions">
            {sessions.isLoading ? <Spinner /> : <p className="text-3xl font-bold text-slate-900">{sessions.data?.length ?? 0}</p>}
            <p className="mt-1 text-xs text-slate-500">Devices currently signed in to your account</p>
          </Card>
          <Card title="Access level">
            <div className="flex flex-wrap gap-2">{access.roles.map((r) => <Badge key={r} tone="indigo">{r}</Badge>)}</div>
            <p className="mt-2 text-xs text-slate-500">{access.permissions.length} permissions granted</p>
          </Card>
        </div>
      )}
    </div>
  )
}