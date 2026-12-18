import { useState } from 'react'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { financeApi, type Settlement } from '../../services/financeApi'
import { inr } from '../../services/catalogApi'
import { toApiError } from '../../services/apiClient'
import { Alert, Badge, Button, Card, SelectField, Spinner, TextField } from '../../components/ui'
import { Modal, useToast } from '../../components/feedback'
import { DataTable, Pagination } from '../../components/Table'
import { Chart } from '../../components/Chart'

const tone = (s: string) => (s === 'PAID' ? 'green' : s === 'VOID' ? 'slate' : s === 'APPROVED' ? 'indigo' : 'amber') as 'green' | 'slate' | 'indigo' | 'amber'
const dt = (s: string) => new Date(s).toLocaleDateString()

function SettlementModal({ id, scope, onClose }: { id: string; scope: 'admin' | 'seller'; onClose: () => void }) {
  const qc = useQueryClient(); const toast = useToast()
  const q = useQuery({ queryKey: ['settlement', scope, id], queryFn: () => (scope === 'admin' ? financeApi.settlement(id) : financeApi.sellerSettlement(id)) })
  const [ref, setRef] = useState('')
  const done = (v: unknown, msg: string) => { qc.setQueryData(['settlement', scope, id], v); qc.invalidateQueries({ queryKey: ['settlements'] }); qc.invalidateQueries({ queryKey: ['fin-report'] }); toast('success', msg) }
  const approve = useMutation({ mutationFn: () => financeApi.approve(id), onSuccess: (v) => done(v, 'Settlement approved'), onError: (e) => toast('error', toApiError(e).message) })
  const pay = useMutation({ mutationFn: () => financeApi.pay(id, ref.trim()), onSuccess: (v) => done(v, 'Payout recorded as paid'), onError: (e) => toast('error', toApiError(e).message) })
  const voidIt = useMutation({ mutationFn: () => financeApi.voidIt(id), onSuccess: (v) => done(v, 'Draft voided; its items return to the next run'), onError: (e) => toast('error', toApiError(e).message) })
  const v = q.data; const s = v?.settlement
  return (
    <Modal title="Settlement" onClose={onClose} wide>
      {!v || !s ? <Spinner /> : (
        <div className="space-y-3 text-sm">
          <div className="flex flex-wrap items-center gap-2"><Badge tone={tone(s.status)}>{s.status}</Badge><span className="text-slate-600">{dt(s.periodStart)} – {dt(s.periodEnd)} · seller <span className="font-mono text-xs">{s.sellerId.slice(0, 8)}</span></span></div>
          <dl className="grid grid-cols-2 gap-2 rounded-lg bg-slate-50 p-3 sm:grid-cols-4"><div><dt className="text-xs text-slate-500">Gross sales</dt><dd className="font-semibold">{inr(s.grossTotal)}</dd></div><div><dt className="text-xs text-slate-500">Refunds</dt><dd className="font-semibold">− {inr(s.refundTotal)}</dd></div>
            <div><dt className="text-xs text-slate-500">Commission (net)</dt><dd className="font-semibold">− {inr(s.commissionTotal)}</dd></div><div><dt className="text-xs text-slate-500">Net payable</dt><dd className="text-base font-bold" data-testid="net-payable">{inr(s.netPayable)}</dd></div></dl>
          <DataTable rows={v.commissions} rowKey={(c) => c.id} empty="No commission lines (refund adjustment only)." columns={[{ header: 'Order', cell: (c) => c.orderNumber }, { header: 'SKU', cell: (c) => <span className="font-mono text-xs">{c.sku}</span> }, { header: 'Gross', cell: (c) => inr(c.grossAmount) }, { header: 'Rate', cell: (c) => `${c.commissionRate}%` }, { header: 'Commission', cell: (c) => inr(c.commissionAmount) }, { header: 'Refunded', cell: (c) => (c.refundedAmount > 0 ? inr(c.refundedAmount) : '-') }]} />
          {v.payout && <p>Payout: <Badge tone={v.payout.status === 'PAID' ? 'green' : 'amber'}>{v.payout.status}</Badge> {inr(v.payout.amount)} {v.payout.bankRef && <>· bank reference <span className="font-mono">{v.payout.bankRef}</span></>}</p>}
          {s.netPayable <= 0 && s.status !== 'VOID' && <Alert kind="info">The net amount is not positive, so no payout is created. The balance carries into the seller's account history.</Alert>}
          {scope === 'admin' && (<div className="space-y-2">
            {s.status === 'DRAFT' && <div className="flex gap-2"><Button loading={approve.isPending} onClick={() => approve.mutate()}>Approve settlement</Button><Button variant="danger" loading={voidIt.isPending} onClick={() => voidIt.mutate()}>Void draft</Button></div>}
            {s.status === 'APPROVED' && v.payout && <div className="flex items-end gap-2"><div className="flex-1"><TextField label="Bank transfer reference" value={ref} onChange={(e) => setRef(e.target.value)} hint="Enter the reference from the bank transfer you made outside this system" /></div><Button disabled={ref.trim().length < 4} loading={pay.isPending} onClick={() => pay.mutate()}>Mark as paid</Button></div>}
            {s.status === 'APPROVED' && !v.payout && <Button loading={pay.isPending} onClick={() => { setRef('NO-PAYOUT'); pay.mutate() }}>Close settlement</Button>}</div>)}
        </div>)}
    </Modal>
  )
}

// ---------------- admin ----------------
function RunCard() {
  const qc = useQueryClient(); const toast = useToast()
  const day = (d: Date) => { d.setMinutes(d.getMinutes() - d.getTimezoneOffset()); return d.toISOString().slice(0, 16) }
  const [from, setFrom] = useState(day(new Date(Date.now() - 30 * 86400000))); const [to, setTo] = useState(day(new Date(Date.now() + 3600000)))
  const m = useMutation({ mutationFn: () => financeApi.run(new Date(from).toISOString(), new Date(to).toISOString()), onSuccess: (r) => { qc.invalidateQueries({ queryKey: ['settlements'] }); qc.invalidateQueries({ queryKey: ['fin-report'] }); qc.invalidateQueries({ queryKey: ['commissions'] }); toast('success', `${r.newCommissions} new commission line(s), ${r.refundsApplied} refund(s) applied, ${r.settlements.length} settlement(s) drafted`) } })
  return (
    <Card title="Run settlement">
      <form className="grid gap-3 sm:grid-cols-[1fr_1fr_auto] sm:items-end" onSubmit={(e) => { e.preventDefault(); m.mutate() }}>
        <TextField label="Deliveries from" type="datetime-local" value={from} onChange={(e) => setFrom(e.target.value)} /><TextField label="Deliveries until" type="datetime-local" value={to} onChange={(e) => setTo(e.target.value)} />
        <Button type="submit" loading={m.isPending} disabled={!from || !to || new Date(to) <= new Date(from)}>Calculate settlements</Button></form>
      {m.error && <div className="mt-2"><Alert>{toApiError(m.error).message}</Alert></div>}
      <p className="mt-2 text-xs text-slate-500">Each delivered item earns commission once; refunds already paid to customers are netted off. Running again never double counts.</p>
    </Card>
  )
}

function SettlementsTab() {
  const [status, setStatus] = useState(''); const [page, setPage] = useState(0); const [open, setOpen] = useState<string | null>(null)
  const list = useQuery({ queryKey: ['settlements', 'admin', status, page], queryFn: () => financeApi.settlements({ status, page }), placeholderData: (p) => p })
  return (
    <div className="space-y-4"><RunCard />
      <Card title="Settlements"><div className="mb-3 w-56"><SelectField label="Status" value={status} onChange={(e) => { setStatus(e.target.value); setPage(0) }}><option value="">All</option><option>DRAFT</option><option>APPROVED</option><option>PAID</option><option>VOID</option></SelectField></div>
        {list.error && <Alert>{toApiError(list.error).message}</Alert>}
        <DataTable loading={list.isLoading} rows={list.data?.items} rowKey={(s) => s.id} empty="No settlements yet."
          columns={[{ header: 'Period', cell: (s) => `${dt(s.periodStart)} – ${dt(s.periodEnd)}` }, { header: 'Seller', cell: (s) => <span className="font-mono text-xs">{s.sellerId.slice(0, 8)}</span> }, { header: 'Gross', cell: (s) => inr(s.grossTotal) }, { header: 'Net payable', cell: (s) => <b>{inr(s.netPayable)}</b> }, { header: 'Status', cell: (s) => <Badge tone={tone(s.status)}>{s.status}</Badge> },
            { header: '', cell: (s: Settlement) => <Button variant="secondary" aria-label={`Open settlement ${s.id.slice(0, 8)}`} onClick={() => setOpen(s.id)}>Open</Button> }]} />
        {list.data && <Pagination page={page} size={10} total={list.data.total} onPage={setPage} />}</Card>
      {open && <SettlementModal id={open} scope="admin" onClose={() => setOpen(null)} />}</div>
  )
}

function RulesTab() {
  const qc = useQueryClient(); const toast = useToast(); const rules = useQuery({ queryKey: ['rules'], queryFn: financeApi.rules })
  const [scope, setScope] = useState('SELLER'); const [value, setValue] = useState(''); const [rate, setRate] = useState('10')
  const add = useMutation({ mutationFn: () => financeApi.createRule({ scopeType: scope, scopeValue: scope === 'SELLER' ? value.trim() : undefined, ratePercent: Number(rate) }), onSuccess: () => { qc.invalidateQueries({ queryKey: ['rules'] }); toast('success', 'Commission rule added'); setValue('') } })
  const tog = useMutation({ mutationFn: (r: { id: string; status: string }) => financeApi.ruleStatus(r.id, r.status === 'ACTIVE' ? 'INACTIVE' : 'ACTIVE'), onSuccess: () => qc.invalidateQueries({ queryKey: ['rules'] }), onError: (e) => toast('error', toApiError(e).message) })
  const bad = !(Number(rate) >= 0 && Number(rate) <= 50) || (scope === 'SELLER' && value.trim().length < 8)
  return (
    <div className="space-y-4"><Card title="Commission rules"><p className="mb-3 text-sm text-slate-600">A seller-specific rule wins over the global rule. Rates are percentages of the delivered line value (after discounts).</p>
      <DataTable loading={rules.isLoading} rows={rules.data} rowKey={(r) => r.id} empty="No rules." columns={[{ header: 'Applies to', cell: (r) => (r.scopeType === 'GLOBAL' ? 'All sellers' : `Seller ${r.scopeValue?.slice(0, 8)}…`) }, { header: 'Rate', cell: (r) => <b>{r.ratePercent}%</b> }, { header: 'Status', cell: (r) => <Badge tone={r.status === 'ACTIVE' ? 'green' : 'slate'}>{r.status}</Badge> }, { header: 'Added', cell: (r) => dt(r.createdAt) },
        { header: '', cell: (r) => <Button variant="secondary" aria-label={`${r.status === 'ACTIVE' ? 'Deactivate' : 'Activate'} rule`} onClick={() => tog.mutate(r)}>{r.status === 'ACTIVE' ? 'Deactivate' : 'Activate'}</Button> }]} /></Card>
      <Card title="Add rule"><form className="grid gap-3 sm:grid-cols-4 sm:items-end" onSubmit={(e) => { e.preventDefault(); add.mutate() }}>
        <SelectField label="Applies to" value={scope} onChange={(e) => setScope(e.target.value)}><option value="SELLER">One seller</option><option value="GLOBAL">All sellers</option></SelectField>
        <TextField label="Seller id" disabled={scope !== 'SELLER'} value={value} onChange={(e) => setValue(e.target.value)} /><TextField label="Commission %" inputMode="decimal" value={rate} onChange={(e) => setRate(e.target.value)} /><Button type="submit" disabled={bad} loading={add.isPending}>Add rule</Button></form>
        {add.error && <div className="mt-2"><Alert>{toApiError(add.error).message}</Alert></div>}</Card></div>
  )
}

function CommissionsTab() {
  const [page, setPage] = useState(0); const q = useQuery({ queryKey: ['commissions', 'admin', page], queryFn: () => financeApi.commissions(page), placeholderData: (p) => p })
  return <Card title="Commission lines">{q.error && <Alert>{toApiError(q.error).message}</Alert>}<DataTable loading={q.isLoading} rows={q.data?.items} rowKey={(c) => c.id} empty="Nothing earned yet. Run a settlement after deliveries."
    columns={[{ header: 'Order', cell: (c) => c.orderNumber }, { header: 'SKU', cell: (c) => <span className="font-mono text-xs">{c.sku}</span> }, { header: 'Gross', cell: (c) => inr(c.grossAmount) }, { header: 'Rate', cell: (c) => `${c.commissionRate}%` }, { header: 'Commission', cell: (c) => inr(c.commissionAmount) }, { header: 'Status', cell: (c) => <Badge tone={c.status === 'SETTLED' ? 'green' : 'amber'}>{c.status}</Badge> }]} />
    {q.data && <Pagination page={page} size={12} total={q.data.total} onPage={setPage} />}</Card>
}

function PayoutsTab() {
  const [page, setPage] = useState(0); const q = useQuery({ queryKey: ['payouts', 'admin', page], queryFn: () => financeApi.payouts(page), placeholderData: (p) => p })
  return <Card title="Payouts">{q.error && <Alert>{toApiError(q.error).message}</Alert>}<DataTable loading={q.isLoading} rows={q.data?.items} rowKey={(p) => p.id} empty="No payouts yet."
    columns={[{ header: 'Created', cell: (p) => dt(p.createdAt) }, { header: 'Seller', cell: (p) => <span className="font-mono text-xs">{p.sellerId.slice(0, 8)}</span> }, { header: 'Amount', cell: (p) => <b>{inr(p.amount)}</b> }, { header: 'Bank reference', cell: (p) => p.bankRef ?? '-' }, { header: 'Status', cell: (p) => <Badge tone={p.status === 'PAID' ? 'green' : 'amber'}>{p.status}</Badge> }]} />
    {q.data && <Pagination page={page} size={12} total={q.data.total} onPage={setPage} />}</Card>
}

function ReportTab() {
  const r = useQuery({ queryKey: ['fin-report'], queryFn: financeApi.report })
  if (r.error) return <Alert>{toApiError(r.error).message}</Alert>; if (!r.data) return <Spinner />
  const d = r.data; const top = d.bySeller.slice(0, 8)
  const data = { labels: top.map((s) => s.sellerId.slice(0, 8)), datasets: [{ label: 'Gross sales', data: top.map((s) => s.gross), backgroundColor: '#818cf8' }, { label: 'Commission', data: top.map((s) => s.commission), backgroundColor: '#34d399' }, { label: 'Refunds', data: top.map((s) => s.refunds), backgroundColor: '#f87171' }] }
  return (
    <div className="space-y-4"><div className="grid gap-3 sm:grid-cols-5">{[['Commission earned', d.commissionEarned], ['Gross delivered', d.grossDelivered], ['Refunds netted', d.refundsApplied], ['Payable (pending)', d.payablePending], ['Paid out', d.paidOut]].map(([l, v]) => <Card key={l as string}><p className="text-2xl font-bold">{inr(v as number)}</p><p className="text-xs text-slate-500">{l}</p></Card>)}</div>
      <Card title="Top sellers"><div className="h-64"><Chart type="bar" data={data} options={{ maintainAspectRatio: false, plugins: { legend: { position: 'bottom' } } }} style={{ height: '100%' }} /></div></Card></div>
  )
}

export function FinanceAdminPage() {
  const [tab, setTab] = useState<'settlements' | 'rules' | 'commissions' | 'payouts' | 'report'>('settlements')
  const tabs: [typeof tab, string][] = [['settlements', 'Settlements'], ['rules', 'Commission rules'], ['commissions', 'Commissions'], ['payouts', 'Payouts'], ['report', 'Financial report']]
  return (
    <div className="space-y-4"><div><h1 className="text-2xl font-bold text-slate-900">Seller finance</h1><p className="text-sm text-slate-500">Commission, settlements and payouts.</p></div>
      <div role="tablist" className="flex flex-wrap gap-2 border-b border-slate-200">{tabs.map(([k, l]) => <button key={k} role="tab" aria-selected={tab === k} onClick={() => setTab(k)} className={`-mb-px border-b-2 px-3 py-2 text-sm font-medium ${tab === k ? 'border-indigo-600 text-indigo-600' : 'border-transparent text-slate-500 hover:text-slate-800'}`}>{l}</button>)}</div>
      {tab === 'settlements' && <SettlementsTab />}{tab === 'rules' && <RulesTab />}{tab === 'commissions' && <CommissionsTab />}{tab === 'payouts' && <PayoutsTab />}{tab === 'report' && <ReportTab />}</div>
  )
}

// ---------------- seller ----------------
export function SellerEarningsPage() {
  const s = useQuery({ queryKey: ['seller-fin'], queryFn: financeApi.sellerSummary })
  const [cp, setCp] = useState(0); const [sp, setSp] = useState(0); const [pp, setPp] = useState(0); const [open, setOpen] = useState<string | null>(null)
  const com = useQuery({ queryKey: ['seller-commissions', cp], queryFn: () => financeApi.sellerCommissions(cp), placeholderData: (p) => p })
  const set = useQuery({ queryKey: ['seller-settlements', sp], queryFn: () => financeApi.sellerSettlements(sp), placeholderData: (p) => p })
  const pay = useQuery({ queryKey: ['seller-payouts', pp], queryFn: () => financeApi.sellerPayouts(pp), placeholderData: (p) => p })
  const d = s.data
  return (
    <div className="space-y-5"><div><h1 className="text-2xl font-bold text-slate-900">Earnings</h1><p className="text-sm text-slate-500">What you sold, the platform commission and what has been paid to you.</p></div>
      {s.error && <Alert>{toApiError(s.error).message}</Alert>}
      <div className="grid gap-3 sm:grid-cols-2 lg:grid-cols-4">{[['Earned, not yet settled', d?.earnedNotSettled], ['Awaiting payout', d?.awaitingPayout], ['Paid out', d?.paidOut], ['Commission rate', undefined]].map(([l, v]) => <Card key={l as string}><p className="text-2xl font-bold">{l === 'Commission rate' ? (d ? `${d.rate}%` : '-') : v == null ? '-' : inr(v as number)}</p><p className="text-xs text-slate-500">{l}</p></Card>)}</div>
      <Card title="Commission details"><DataTable loading={com.isLoading} rows={com.data?.items} rowKey={(c) => c.id} empty="No delivered orders have been commissioned yet."
        columns={[{ header: 'Order', cell: (c) => c.orderNumber }, { header: 'SKU', cell: (c) => <span className="font-mono text-xs">{c.sku}</span> }, { header: 'Sale', cell: (c) => inr(c.grossAmount) }, { header: 'Commission', cell: (c) => `${inr(c.commissionAmount)} (${c.commissionRate}%)` }, { header: 'You earn', cell: (c) => <b>{inr(c.netAmount)}</b> }, { header: 'Status', cell: (c) => <Badge tone={c.status === 'SETTLED' ? 'green' : 'amber'}>{c.status}</Badge> }]} />
        {com.data && <Pagination page={cp} size={10} total={com.data.total} onPage={setCp} />}</Card>
      <Card title="Settlement history"><DataTable loading={set.isLoading} rows={set.data?.items} rowKey={(x) => x.id} empty="No settlements yet." columns={[{ header: 'Period', cell: (x) => `${dt(x.periodStart)} – ${dt(x.periodEnd)}` }, { header: 'Gross', cell: (x) => inr(x.grossTotal) }, { header: 'Net', cell: (x) => <b>{inr(x.netPayable)}</b> }, { header: 'Status', cell: (x) => <Badge tone={tone(x.status)}>{x.status}</Badge> }, { header: '', cell: (x) => <Button variant="secondary" aria-label={`Open settlement ${x.id.slice(0, 8)}`} onClick={() => setOpen(x.id)}>Details</Button> }]} />
        {set.data && <Pagination page={sp} size={10} total={set.data.total} onPage={setSp} />}</Card>
      <Card title="Payout details"><DataTable loading={pay.isLoading} rows={pay.data?.items} rowKey={(x) => x.id} empty="No payouts yet." columns={[{ header: 'Created', cell: (x) => dt(x.createdAt) }, { header: 'Amount', cell: (x) => <b>{inr(x.amount)}</b> }, { header: 'Bank reference', cell: (x) => x.bankRef ?? '-' }, { header: 'Status', cell: (x) => <Badge tone={x.status === 'PAID' ? 'green' : 'amber'}>{x.status}</Badge> }]} />
        {pay.data && <Pagination page={pp} size={10} total={pay.data.total} onPage={setPp} />}</Card>
      {open && <SettlementModal id={open} scope="seller" onClose={() => setOpen(null)} />}</div>
  )
}
