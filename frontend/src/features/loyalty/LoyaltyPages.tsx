import { useState } from 'react'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { api, toApiError } from '../../services/apiClient'
import { Alert, Badge, Button, Card, SelectField, Spinner, TextField } from '../../components/ui'
import { Modal, useToast } from '../../components/feedback'
import { DataTable, Pagination } from '../../components/Table'

const d = <T,>(p: Promise<{ data: T }>) => p.then((r) => r.data)
const when = (v?: string | null) => (v ? new Date(v).toLocaleDateString() : '-')
const key = () => 'loy-' + crypto.randomUUID().replace(/-/g, '')

interface Account { id: string; userId: string; pointsBalance: number; lifetimePoints: number; status: string; tier: string; pendingPoints: number; expiringSoon: number; expiringSoonAt?: string | null; nextTier?: string | null; pointsToNextTier?: number | null }
interface Tx { id: string; type: string; points: number; remaining: number; status: string; reference: string; orderNumber?: string | null; eligibleAt?: string | null; expiresAt?: string | null; note?: string | null; createdAt: string }
interface Reward { id: string; name: string; description?: string; pointsCost: number; value: number; validDays: number; status: string }
interface Redemption { rewardName: string; points: number; couponCode: string; value: number; validTo: string; newBalance: number }
interface Rules { pointsPer100: number; holdDays: number; expiryDays: number; silverAt: number; goldAt: number }
interface Paged<T> { items: T[]; page: number; size: number; total: number; totalPages: number }

const loyalty = {
  me: () => d(api.get<Account>('/api/customer/loyalty')), rules: () => d(api.get<Rules>('/api/customer/loyalty/rules')), rewards: () => d(api.get<Reward[]>('/api/customer/loyalty/rewards')),
  txs: (page: number, type: string) => d(api.get<Paged<Tx>>('/api/customer/loyalty/transactions', { params: { page, size: 10, type: type || undefined } })),
  redeem: (rewardId: string, k: string) => d(api.post<Redemption>('/api/customer/loyalty/redeem', { rewardId }, { headers: { 'Idempotency-Key': k } })),
}
const TIER_TONE = { BRONZE: 'amber', SILVER: 'slate', GOLD: 'indigo' } as const

export function LoyaltyPage() {
  const qc = useQueryClient(); const toast = useToast(); const [page, setPage] = useState(0); const [type, setType] = useState(''); const [pick, setPick] = useState<Reward | null>(null); const [won, setWon] = useState<Redemption | null>(null); const [idem, setIdem] = useState(key())
  const me = useQuery({ queryKey: ['loyalty'], queryFn: loyalty.me }); const rules = useQuery({ queryKey: ['loyalty-rules'], queryFn: loyalty.rules }); const rewards = useQuery({ queryKey: ['loyalty-rewards'], queryFn: loyalty.rewards })
  const txs = useQuery({ queryKey: ['loyalty-tx', page, type], queryFn: () => loyalty.txs(page, type), placeholderData: (p) => p })
  const redeem = useMutation({ mutationFn: (r: Reward) => loyalty.redeem(r.id, idem), onSuccess: (r) => { setWon(r); setPick(null); setIdem(key()); qc.invalidateQueries({ queryKey: ['loyalty'] }); qc.invalidateQueries({ queryKey: ['loyalty-tx'] }) }, onError: (e) => toast('error', toApiError(e).message) })
  if (me.isLoading) return <Spinner />
  const a = me.data
  return (
    <div className="space-y-5">
      <div><h1 className="text-2xl font-bold text-slate-900">Rewards</h1><p className="text-sm text-slate-500">{rules.data ? `Earn ${rules.data.pointsPer100} points for every Rs 100 on delivered orders. Points are released ${rules.data.holdDays} days after delivery and expire after ${rules.data.expiryDays} days.` : 'Earn points on delivered orders.'}</p></div>
      {me.error && <Alert>{toApiError(me.error).message}</Alert>}
      {a && (
        <div className="grid gap-3 sm:grid-cols-4">
          <Card><p className="text-3xl font-bold" data-testid="points-balance">{a.pointsBalance}</p><p className="text-xs text-slate-500">Points you can use</p></Card>
          <Card><p className="text-3xl font-bold">{a.pendingPoints}</p><p className="text-xs text-slate-500">Points on the way</p></Card>
          <Card><div className="flex items-center gap-2"><Badge tone={TIER_TONE[a.tier as keyof typeof TIER_TONE] ?? 'slate'}>{a.tier}</Badge></div><p className="mt-1 text-xs text-slate-500">{a.nextTier ? `${a.pointsToNextTier} more lifetime points to ${a.nextTier}` : 'Top tier'}</p></Card>
          <Card><p className="text-3xl font-bold">{a.expiringSoon}</p><p className="text-xs text-slate-500">{a.expiringSoon > 0 ? `expire by ${when(a.expiringSoonAt)}` : 'Nothing expiring in 30 days'}</p></Card>
        </div>)}
      <Card title="Redeem points for a coupon">
        {rewards.isLoading ? <Spinner /> : <div className="grid gap-3 sm:grid-cols-3">{rewards.data?.map((r) => (
          <div key={r.id} className="rounded-xl border border-slate-200 p-4"><p className="font-semibold">{r.name}</p><p className="text-xs text-slate-500">{r.description}</p>
            <p className="mt-2 text-sm">{r.pointsCost} points · valid {r.validDays} days</p>
            <Button className="mt-2" variant="secondary" disabled={!a || a.pointsBalance < r.pointsCost} onClick={() => setPick(r)} aria-label={`Redeem ${r.name}`}>{a && a.pointsBalance < r.pointsCost ? `Need ${r.pointsCost - a.pointsBalance} more` : 'Redeem'}</Button></div>))}</div>}
      </Card>
      <Card title="History">
        <div className="mb-3 w-56"><SelectField label="Type" value={type} onChange={(e) => { setType(e.target.value); setPage(0) }}><option value="">All</option><option value="EARN">Earned</option><option value="REDEEM">Redeemed</option><option value="EXPIRE">Expired</option><option value="REVERSE">Taken back</option><option value="ADJUST">Adjustments</option></SelectField></div>
        <DataTable loading={txs.isLoading} rows={txs.data?.items} rowKey={(r) => r.id} empty="No points activity yet. Order something and it will show up here."
          columns={[{ header: 'Date', cell: (r) => when(r.createdAt) }, { header: 'What', cell: (r) => <span>{r.note ?? r.type}{r.orderNumber ? <span className="text-xs text-slate-500"> · {r.orderNumber}</span> : null}</span> },
            { header: 'Points', cell: (r) => <b className={r.points < 0 ? 'text-red-600' : 'text-green-700'}>{r.points > 0 ? '+' : ''}{r.points}</b> },
            { header: 'Status', cell: (r) => r.status === 'PENDING' ? <Badge tone="amber">releases {when(r.eligibleAt)}</Badge> : r.status === 'CANCELLED' ? <Badge tone="red">cancelled</Badge> : <Badge tone="green">done</Badge> }]} />
        {txs.data && <Pagination page={page} size={10} total={txs.data.total} onPage={setPage} />}
      </Card>
      {pick && <Modal title={`Redeem ${pick.name}`} onClose={() => setPick(null)}><div className="space-y-4"><p className="text-sm">This spends <b>{pick.pointsCost} points</b> and gives you a single-use coupon worth Rs {pick.value} that is valid for {pick.validDays} days.</p>
        <div className="flex justify-end gap-2"><Button variant="secondary" onClick={() => setPick(null)}>Cancel</Button><Button loading={redeem.isPending} onClick={() => redeem.mutate(pick)}>Spend {pick.pointsCost} points</Button></div></div></Modal>}
      {won && <Modal title="Your coupon" onClose={() => setWon(null)}><div className="space-y-3 text-center"><p className="text-sm">Use this code in your cart before {when(won.validTo)}:</p><p className="rounded-lg bg-slate-100 py-3 font-mono text-2xl font-bold tracking-widest" data-testid="coupon-code">{won.couponCode}</p><p className="text-xs text-slate-500">Rs {won.value} off. Balance now {won.newBalance} points.</p><Button onClick={() => { void navigator.clipboard?.writeText(won.couponCode); toast('success', 'Code copied') }}>Copy code</Button></div></Modal>}
    </div>
  )
}

// ---------------- admin ----------------
interface Stats { accounts: number; pointsOutstanding: number; pointsEarned: number; pointsRedeemed: number; pointsExpired: number; pendingPoints: number }
export function LoyaltyAdminPage() {
  const qc = useQueryClient(); const toast = useToast(); const [q, setQ] = useState(''); const [page, setPage] = useState(0); const [look, setLook] = useState<string | null>(null); const [adj, setAdj] = useState<{ userId: string } | null>(null)
  const stats = useQuery({ queryKey: ['loy-stats'], queryFn: () => d(api.get<Stats>('/api/admin/loyalty/stats')) })
  const rules = useQuery({ queryKey: ['loy-admin-rules'], queryFn: () => d(api.get<Rules>('/api/admin/loyalty/rules')) })
  const list = useQuery({ queryKey: ['loy-accounts', q, page], queryFn: () => d(api.get<Paged<{ id: string; userId: string; pointsBalance: number; lifetimePoints: number; status: string }>>('/api/admin/loyalty/accounts', { params: { q: q || undefined, page, size: 10 } })), placeholderData: (p) => p })
  const rewards = useQuery({ queryKey: ['loy-rewards-admin'], queryFn: () => d(api.get<Reward[]>('/api/admin/loyalty/rewards')) })
  const detail = useQuery({ queryKey: ['loy-detail', look], queryFn: () => d(api.get<{ account: Account; transactions: Paged<Tx> }>(`/api/admin/loyalty/accounts/${look}`)), enabled: !!look })
  const flip = useMutation({ mutationFn: (r: Reward) => d(api.put(`/api/admin/loyalty/rewards/${r.id}/status`, { status: r.status === 'ACTIVE' ? 'INACTIVE' : 'ACTIVE' })), onSuccess: () => qc.invalidateQueries({ queryKey: ['loy-rewards-admin'] }), onError: (e) => toast('error', toApiError(e).message) })
  const tile = (l: string, v?: number) => <Card key={l}><p className="text-2xl font-bold">{v ?? '-'}</p><p className="text-xs text-slate-500">{l}</p></Card>
  return (
    <div className="space-y-5">
      <div><h1 className="text-2xl font-bold text-slate-900">Loyalty programme</h1><p className="text-sm text-slate-500">{rules.data ? `${rules.data.pointsPer100} points per Rs 100 · released after ${rules.data.holdDays} days · expire after ${rules.data.expiryDays} days. Change these in Platform config (System rules, loyalty.*).` : ''}</p></div>
      {stats.error && <Alert>{toApiError(stats.error).message}</Alert>}
      <div className="grid gap-3 sm:grid-cols-3 lg:grid-cols-6">{[tile('Members', stats.data?.accounts), tile('Points outstanding', stats.data?.pointsOutstanding), tile('Earned', stats.data?.pointsEarned), tile('Redeemed', stats.data?.pointsRedeemed), tile('Expired', stats.data?.pointsExpired), tile('Waiting to release', stats.data?.pendingPoints)]}</div>
      <Card title="Members">
        <div className="mb-3 w-72"><TextField label="Search by user id" value={q} onChange={(e) => { setQ(e.target.value); setPage(0) }} /></div>
        <DataTable loading={list.isLoading} rows={list.data?.items} rowKey={(r) => r.id} empty="No loyalty members yet."
          columns={[{ header: 'User', cell: (r) => <span className="font-mono text-xs">{r.userId}</span> }, { header: 'Balance', cell: (r) => <b>{r.pointsBalance}</b> }, { header: 'Lifetime', cell: (r) => r.lifetimePoints },
            { header: '', cell: (r) => <div className="flex gap-1"><Button variant="secondary" onClick={() => setLook(r.userId)} aria-label={`Open ${r.userId}`}>Open</Button><Button variant="secondary" onClick={() => setAdj({ userId: r.userId })} aria-label={`Adjust ${r.userId}`}>Adjust</Button></div> }]} />
        {list.data && <Pagination page={page} size={10} total={list.data.total} onPage={setPage} />}
      </Card>
      <Card title="Rewards">
        <DataTable rows={rewards.data} loading={rewards.isLoading} rowKey={(r) => r.id} empty="No rewards."
          columns={[{ header: 'Reward', cell: (r) => r.name }, { header: 'Cost', cell: (r) => `${r.pointsCost} points` }, { header: 'Coupon value', cell: (r) => `Rs ${r.value}` }, { header: 'Valid', cell: (r) => `${r.validDays} days` },
            { header: 'Status', cell: (r) => <Badge tone={r.status === 'ACTIVE' ? 'green' : 'slate'}>{r.status.toLowerCase()}</Badge> }, { header: '', cell: (r) => <Button variant="secondary" loading={flip.isPending} onClick={() => flip.mutate(r)}>{r.status === 'ACTIVE' ? 'Switch off' : 'Switch on'}</Button> }]} />
      </Card>
      {look && <Modal title="Member" onClose={() => setLook(null)} wide>{detail.isLoading ? <Spinner /> : detail.data && <div className="space-y-3 text-sm"><p>Balance <b>{detail.data.account.pointsBalance}</b> · lifetime {detail.data.account.lifetimePoints} · tier <Badge>{detail.data.account.tier}</Badge> · waiting {detail.data.account.pendingPoints}</p>
        <DataTable rows={detail.data.transactions.items} rowKey={(r) => r.id} columns={[{ header: 'Date', cell: (r) => when(r.createdAt) }, { header: 'Type', cell: (r) => r.type }, { header: 'Points', cell: (r) => r.points }, { header: 'Status', cell: (r) => r.status }, { header: 'Note', cell: (r) => r.note ?? r.reference }]} /></div>}</Modal>}
      {adj && <AdjustModal userId={adj.userId} onClose={() => setAdj(null)} />}
    </div>
  )
}

function AdjustModal({ userId, onClose }: { userId: string; onClose: () => void }) {
  const qc = useQueryClient(); const toast = useToast(); const [pts, setPts] = useState('100'); const [reason, setReason] = useState('')
  const m = useMutation({ mutationFn: () => d(api.post('/api/admin/loyalty/adjust', { userId, points: Number(pts), reason: reason.trim() })), onSuccess: () => { toast('success', 'Points adjusted'); qc.invalidateQueries({ queryKey: ['loy-accounts'] }); qc.invalidateQueries({ queryKey: ['loy-stats'] }); onClose() } })
  const n = Number(pts); const ok = Number.isInteger(n) && n !== 0 && Math.abs(n) <= 100000 && reason.trim().length >= 5
  return (
    <Modal title="Adjust points" onClose={onClose}><form className="space-y-4" onSubmit={(e) => { e.preventDefault(); m.mutate() }}>{m.error && <Alert>{toApiError(m.error).message}</Alert>}
      <p className="font-mono text-xs text-slate-500">{userId}</p><TextField label="Points (negative to take away)" value={pts} onChange={(e) => setPts(e.target.value)} inputMode="numeric" /><TextField label="Reason (kept in the history)" value={reason} onChange={(e) => setReason(e.target.value)} maxLength={200} />
      <div className="flex justify-end gap-2"><Button type="button" variant="secondary" onClick={onClose}>Cancel</Button><Button type="submit" loading={m.isPending} disabled={!ok}>Apply</Button></div></form></Modal>
  )
}
