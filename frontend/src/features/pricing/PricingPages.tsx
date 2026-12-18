import { useState } from 'react'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { pricingApi, type Coupon, type CouponInput, type Promotion } from '../../services/pricingApi'
import { inr } from '../../services/catalogApi'
import { catalogApi } from '../../services/catalogApi'
import { toApiError } from '../../services/apiClient'
import { Alert, Badge, Button, Card, SelectField, TextField } from '../../components/ui'
import { Modal, useToast } from '../../components/feedback'
import { DataTable, Pagination } from '../../components/Table'

const day = (iso: string) => new Date(iso).toLocaleDateString()
const toIso = (local: string) => new Date(local).toISOString()
const inDays = (n: number) => { const d = new Date(Date.now() + n * 86400000); d.setMinutes(d.getMinutes() - d.getTimezoneOffset()); return d.toISOString().slice(0, 16) }
const value = (type: string, v: number) => (type === 'PERCENT' ? `${v}%` : inr(v))
const live = (from: string, to: string, status: string) => status === 'ACTIVE' && new Date(from) <= new Date() && new Date(to) > new Date()

function CouponModal({ onClose }: { onClose: () => void }) {
  const qc = useQueryClient(); const toast = useToast(); const cats = useQuery({ queryKey: ['categories'], queryFn: catalogApi.categories })
  const [f, setF] = useState({ code: '', description: '', discountType: 'PERCENT', discountValue: '', minOrderAmount: '0', maxDiscount: '', usageLimit: '', perUserLimit: '1', validFrom: inDays(0), validTo: inDays(30), categoryId: '', restrictedUserId: '' })
  const set = (k: keyof typeof f) => (e: { target: { value: string } }) => setF({ ...f, [k]: e.target.value })
  const num = (s: string) => (s === '' ? undefined : Number(s))
  const errors: Record<string, string> = {}
  if (f.code && !/^[A-Za-z0-9_-]{4,30}$/.test(f.code)) errors.code = '4-30 letters, digits, - or _'
  if (f.discountValue && !(Number(f.discountValue) > 0)) errors.discountValue = 'Must be above 0'
  if (f.discountType === 'PERCENT' && Number(f.discountValue) > 90) errors.discountValue = 'At most 90%'
  if (f.validFrom && f.validTo && new Date(f.validTo) <= new Date(f.validFrom)) errors.validTo = 'Must be after the start'
  if (f.restrictedUserId && !/^[0-9a-f-]{36}$/i.test(f.restrictedUserId)) errors.restrictedUserId = 'Enter a user UUID'
  const bad = !f.code || !f.description.trim() || !f.discountValue || Object.keys(errors).length > 0
  const m = useMutation({
    mutationFn: () => { const b: CouponInput = { code: f.code, description: f.description.trim(), discountType: f.discountType, discountValue: Number(f.discountValue), minOrderAmount: num(f.minOrderAmount), maxDiscount: num(f.maxDiscount), usageLimit: num(f.usageLimit), perUserLimit: num(f.perUserLimit), validFrom: toIso(f.validFrom), validTo: toIso(f.validTo), categoryId: f.categoryId || undefined, restrictedUserId: f.restrictedUserId || undefined }; return pricingApi.createCoupon(b) },
    onSuccess: (c) => { qc.invalidateQueries({ queryKey: ['coupons'] }); qc.invalidateQueries({ queryKey: ['pricing-report'] }); toast('success', `Coupon ${c.code} created`); onClose() },
  })
  return (
    <Modal title="New coupon" onClose={onClose} wide>
      <form className="grid gap-3 sm:grid-cols-2" onSubmit={(e) => { e.preventDefault(); m.mutate() }}>
        {m.error && <div className="sm:col-span-2"><Alert>{toApiError(m.error).message}</Alert></div>}
        <TextField label="Code" value={f.code} onChange={set('code')} error={errors.code} /><TextField label="Description" value={f.description} onChange={set('description')} maxLength={200} />
        <SelectField label="Type" value={f.discountType} onChange={set('discountType')}><option value="PERCENT">Percentage</option><option value="FIXED">Fixed amount</option></SelectField>
        <TextField label={f.discountType === 'PERCENT' ? 'Percent off' : 'Amount off'} inputMode="decimal" value={f.discountValue} onChange={set('discountValue')} error={errors.discountValue} />
        <TextField label="Minimum order amount" inputMode="decimal" value={f.minOrderAmount} onChange={set('minOrderAmount')} /><TextField label="Maximum discount (optional)" inputMode="decimal" value={f.maxDiscount} onChange={set('maxDiscount')} />
        <TextField label="Total usage limit (optional)" inputMode="numeric" value={f.usageLimit} onChange={set('usageLimit')} /><TextField label="Uses per customer" inputMode="numeric" value={f.perUserLimit} onChange={set('perUserLimit')} />
        <TextField label="Valid from" type="datetime-local" value={f.validFrom} onChange={set('validFrom')} /><TextField label="Valid until" type="datetime-local" value={f.validTo} onChange={set('validTo')} error={errors.validTo} />
        <SelectField label="Only for category (optional)" value={f.categoryId} onChange={set('categoryId')}><option value="">Any category</option>{cats.data?.map((c) => <option key={c.id} value={c.id}>{c.name}</option>)}</SelectField>
        <TextField label="Only for customer id (optional)" value={f.restrictedUserId} onChange={set('restrictedUserId')} error={errors.restrictedUserId} />
        <div className="flex justify-end gap-2 sm:col-span-2"><Button variant="secondary" type="button" onClick={onClose}>Cancel</Button><Button type="submit" disabled={bad} loading={m.isPending}>Create coupon</Button></div>
      </form>
    </Modal>
  )
}

function PromotionModal({ onClose }: { onClose: () => void }) {
  const qc = useQueryClient(); const toast = useToast(); const cats = useQuery({ queryKey: ['categories'], queryFn: catalogApi.categories })
  const [f, setF] = useState({ name: '', kind: 'DISCOUNT', discountType: 'PERCENT', discountValue: '', scopeType: 'ALL', scopeValue: '', startsAt: inDays(0), endsAt: inDays(14) })
  const set = (k: keyof typeof f) => (e: { target: { value: string } }) => setF({ ...f, [k]: e.target.value })
  const errs: Record<string, string> = {}
  if (f.discountType === 'PERCENT' && Number(f.discountValue) > 90) errs.discountValue = 'At most 90%'
  if (new Date(f.endsAt) <= new Date(f.startsAt)) errs.endsAt = 'Must be after the start'
  const bad = f.name.trim().length < 3 || !(Number(f.discountValue) > 0) || (f.scopeType !== 'ALL' && !f.scopeValue.trim()) || Object.keys(errs).length > 0
  const m = useMutation({ mutationFn: () => pricingApi.createPromotion({ name: f.name.trim(), kind: f.kind, discountType: f.discountType, discountValue: Number(f.discountValue), scopeType: f.scopeType, scopeValue: f.scopeType === 'ALL' ? undefined : f.scopeValue.trim(), startsAt: toIso(f.startsAt), endsAt: toIso(f.endsAt) }),
    onSuccess: () => { qc.invalidateQueries({ queryKey: ['promotions'] }); toast('success', 'Promotion created'); onClose() } })
  return (
    <Modal title="New promotion" onClose={onClose} wide>
      <form className="grid gap-3 sm:grid-cols-2" onSubmit={(e) => { e.preventDefault(); m.mutate() }}>
        {m.error && <div className="sm:col-span-2"><Alert>{toApiError(m.error).message}</Alert></div>}
        <TextField label="Name" value={f.name} onChange={set('name')} maxLength={100} />
        <SelectField label="Kind" value={f.kind} onChange={set('kind')}><option value="DISCOUNT">Discount</option><option value="OFFER">Offer</option><option value="CAMPAIGN">Campaign</option></SelectField>
        <SelectField label="Type" value={f.discountType} onChange={set('discountType')}><option value="PERCENT">Percentage</option><option value="FIXED">Fixed amount per unit</option></SelectField>
        <TextField label="Value" inputMode="decimal" value={f.discountValue} onChange={set('discountValue')} error={errs.discountValue} />
        <SelectField label="Applies to" value={f.scopeType} onChange={(e) => setF({ ...f, scopeType: e.target.value, scopeValue: '' })}><option value="ALL">Everything</option><option value="CATEGORY">A category</option><option value="SELLER">A seller</option><option value="PRODUCT">A product</option></SelectField>
        {f.scopeType === 'CATEGORY' ? <SelectField label="Category" value={f.scopeValue} onChange={set('scopeValue')}><option value="">Select</option>{cats.data?.map((c) => <option key={c.id} value={c.id}>{c.name}</option>)}</SelectField>
          : f.scopeType === 'ALL' ? <div /> : <TextField label={f.scopeType === 'SELLER' ? 'Seller id' : 'Product id'} value={f.scopeValue} onChange={set('scopeValue')} />}
        <TextField label="Starts" type="datetime-local" value={f.startsAt} onChange={set('startsAt')} /><TextField label="Ends" type="datetime-local" value={f.endsAt} onChange={set('endsAt')} error={errs.endsAt} />
        <p className="text-xs text-slate-500 sm:col-span-2">When several promotions match an item, the one giving the biggest saving applies. Prices never drop to zero.</p>
        <div className="flex justify-end gap-2 sm:col-span-2"><Button variant="secondary" type="button" onClick={onClose}>Cancel</Button><Button type="submit" disabled={bad} loading={m.isPending}>Create promotion</Button></div>
      </form>
    </Modal>
  )
}

function Coupons() {
  const qc = useQueryClient(); const toast = useToast(); const [page, setPage] = useState(0); const [creating, setCreating] = useState(false)
  const list = useQuery({ queryKey: ['coupons', page], queryFn: () => pricingApi.coupons(page), placeholderData: (p) => p })
  const toggle = useMutation({ mutationFn: (c: Coupon) => pricingApi.updateCoupon(c.id, { status: c.status === 'ACTIVE' ? 'INACTIVE' : 'ACTIVE' }), onSuccess: (c) => { qc.invalidateQueries({ queryKey: ['coupons'] }); toast('success', `${c.code} is now ${c.status.toLowerCase()}`) }, onError: (e) => toast('error', toApiError(e).message) })
  return (
    <Card title="Coupons">
      <div className="mb-3 flex justify-end"><Button onClick={() => setCreating(true)}>New coupon</Button></div>
      {list.error && <Alert>{toApiError(list.error).message}</Alert>}
      <DataTable loading={list.isLoading} rows={list.data?.items} rowKey={(c) => c.id} empty="No coupons yet."
        columns={[
          { header: 'Code', cell: (c) => <div><span className="font-mono font-semibold">{c.code}</span><div className="text-xs text-slate-500">{c.description}</div></div> },
          { header: 'Discount', cell: (c) => <div>{value(c.discountType, c.discountValue)}{c.maxDiscount ? <span className="text-xs text-slate-500"> (max {inr(c.maxDiscount)})</span> : null}<div className="text-xs text-slate-500">min order {inr(c.minOrderAmount)}</div></div> },
          { header: 'Used', cell: (c) => `${c.usedCount}${c.usageLimit ? ` / ${c.usageLimit}` : ''}` },
          { header: 'Valid', cell: (c) => `${day(c.validFrom)} – ${day(c.validTo)}` },
          { header: 'Status', cell: (c) => new Date(c.validTo) < new Date() ? <Badge tone="slate">Expired</Badge> : live(c.validFrom, c.validTo, c.status) ? <Badge tone="green">Live</Badge> : <Badge tone="amber">{c.status === 'INACTIVE' ? 'Inactive' : 'Scheduled'}</Badge> },
          { header: '', cell: (c) => <Button variant={c.status === 'ACTIVE' ? 'danger' : 'secondary'} aria-label={`${c.status === 'ACTIVE' ? 'Deactivate' : 'Activate'} ${c.code}`} onClick={() => toggle.mutate(c)}>{c.status === 'ACTIVE' ? 'Deactivate' : 'Activate'}</Button> },
        ]} />
      {list.data && <Pagination page={page} size={10} total={list.data.total} onPage={setPage} />}
      {creating && <CouponModal onClose={() => setCreating(false)} />}
    </Card>
  )
}

function Promotions() {
  const qc = useQueryClient(); const toast = useToast(); const [page, setPage] = useState(0); const [creating, setCreating] = useState(false)
  const list = useQuery({ queryKey: ['promotions', page], queryFn: () => pricingApi.promotions(page), placeholderData: (p) => p })
  const toggle = useMutation({ mutationFn: (p: Promotion) => pricingApi.setPromotionStatus(p.id, p.status === 'ACTIVE' ? 'INACTIVE' : 'ACTIVE'), onSuccess: (p) => { qc.invalidateQueries({ queryKey: ['promotions'] }); toast('success', `${p.name} is now ${p.status.toLowerCase()}`) }, onError: (e) => toast('error', toApiError(e).message) })
  return (
    <Card title="Discounts, offers and campaigns">
      <div className="mb-3 flex justify-end"><Button onClick={() => setCreating(true)}>New promotion</Button></div>
      {list.error && <Alert>{toApiError(list.error).message}</Alert>}
      <DataTable loading={list.isLoading} rows={list.data?.items} rowKey={(p) => p.id} empty="No promotions yet."
        columns={[
          { header: 'Name', cell: (p) => <div className="font-medium">{p.name}<div className="text-xs font-normal text-slate-500">{p.kind.toLowerCase()}</div></div> },
          { header: 'Discount', cell: (p) => value(p.discountType, p.discountValue) },
          { header: 'Applies to', cell: (p) => p.scopeType === 'ALL' ? 'Everything' : `${p.scopeType.toLowerCase()} ${p.scopeValue?.slice(0, 8)}…` },
          { header: 'Runs', cell: (p) => `${day(p.startsAt)} – ${day(p.endsAt)}` },
          { header: 'Status', cell: (p) => live(p.startsAt, p.endsAt, p.status) ? <Badge tone="green">Live</Badge> : <Badge tone="slate">{p.status === 'INACTIVE' ? 'Inactive' : new Date(p.endsAt) < new Date() ? 'Ended' : 'Scheduled'}</Badge> },
          { header: '', cell: (p) => <Button variant="secondary" aria-label={`${p.status === 'ACTIVE' ? 'Deactivate' : 'Activate'} ${p.name}`} onClick={() => toggle.mutate(p)}>{p.status === 'ACTIVE' ? 'Deactivate' : 'Activate'}</Button> },
        ]} />
      {list.data && <Pagination page={page} size={10} total={list.data.total} onPage={setPage} />}
      {creating && <PromotionModal onClose={() => setCreating(false)} />}
    </Card>
  )
}

export function PriceHistory({ scope }: { scope: 'admin' | 'seller' }) {
  const [sku, setSku] = useState(''); const [page, setPage] = useState(0)
  const list = useQuery({ queryKey: ['price-history', scope, sku, page], queryFn: () => pricingApi.history(scope, sku, page), placeholderData: (p) => p })
  return (
    <Card title="Price history">
      <div className="mb-3 w-64"><TextField label="Filter by SKU" value={sku} onChange={(e) => { setSku(e.target.value); setPage(0) }} /></div>
      {list.error && <Alert>{toApiError(list.error).message}</Alert>}
      <DataTable loading={list.isLoading} rows={list.data?.items} rowKey={(h) => h.id} empty="No price changes recorded yet."
        columns={[{ header: 'When', cell: (h) => new Date(h.createdAt).toLocaleString() }, { header: 'SKU', cell: (h) => <span className="font-mono text-xs">{h.sku}</span> }, { header: 'From', cell: (h) => inr(h.oldPrice) }, { header: 'To', cell: (h) => <span className="font-semibold">{inr(h.newPrice)}</span> },
          { header: 'Change', cell: (h) => h.oldPrice ? <span className={h.newPrice > h.oldPrice ? 'text-red-600' : 'text-green-700'}>{h.newPrice > h.oldPrice ? '▲' : '▼'} {Math.abs(((h.newPrice - h.oldPrice) / h.oldPrice) * 100).toFixed(1)}%</span> : <Badge tone="indigo">First price</Badge> }]} />
      {list.data && <Pagination page={page} size={15} total={list.data.total} onPage={setPage} />}
    </Card>
  )
}

function Report() {
  const r = useQuery({ queryKey: ['pricing-report'], queryFn: pricingApi.report })
  if (r.error) return <Alert>{toApiError(r.error).message}</Alert>
  return (
    <Card title="Promotion report">
      <div className="mb-4 grid gap-3 sm:grid-cols-3">
        <div><p className="text-3xl font-bold">{r.data?.totalRedemptions ?? '-'}</p><p className="text-xs text-slate-500">Coupon redemptions</p></div>
        <div><p className="text-3xl font-bold">{r.data ? inr(r.data.totalDiscountGiven) : '-'}</p><p className="text-xs text-slate-500">Discount given</p></div>
        <div><p className="text-3xl font-bold">{r.data?.livePromotions ?? '-'}</p><p className="text-xs text-slate-500">Live promotions</p></div>
      </div>
      <DataTable loading={r.isLoading} rows={r.data?.coupons} rowKey={(c) => c.code} empty="No coupons."
        columns={[{ header: 'Coupon', cell: (c) => <span className="font-mono">{c.code}</span> }, { header: 'Redemptions', cell: (c) => `${c.redemptions}${c.usageLimit ? ` / ${c.usageLimit}` : ''}` }, { header: 'Discount given', cell: (c) => inr(c.discountGiven) }, { header: 'Status', cell: (c) => <Badge tone={c.status === 'ACTIVE' ? 'green' : 'slate'}>{c.status}</Badge> }]} />
    </Card>
  )
}

export function PricingAdminPage() {
  const [tab, setTab] = useState<'coupons' | 'promotions' | 'history' | 'report'>('coupons')
  const tabs: [typeof tab, string][] = [['coupons', 'Coupons'], ['promotions', 'Discounts and campaigns'], ['history', 'Price history'], ['report', 'Reports']]
  return (
    <div className="space-y-4">
      <div><h1 className="text-2xl font-bold text-slate-900">Pricing and promotions</h1><p className="text-sm text-slate-500">Coupons, discounts, offers, campaigns and the price audit trail.</p></div>
      <div role="tablist" className="flex gap-2 border-b border-slate-200">{tabs.map(([k, l]) => <button key={k} role="tab" aria-selected={tab === k} onClick={() => setTab(k)} className={`-mb-px border-b-2 px-3 py-2 text-sm font-medium ${tab === k ? 'border-indigo-600 text-indigo-600' : 'border-transparent text-slate-500 hover:text-slate-800'}`}>{l}</button>)}</div>
      {tab === 'coupons' && <Coupons />}{tab === 'promotions' && <Promotions />}{tab === 'history' && <PriceHistory scope="admin" />}{tab === 'report' && <Report />}
    </div>
  )
}

export function SellerPricingPage() {
  return <div className="space-y-4"><div><h1 className="text-2xl font-bold text-slate-900">Price history</h1><p className="text-sm text-slate-500">Every price change on your products. Change prices from the product page.</p></div><PriceHistory scope="seller" /></div>
}
