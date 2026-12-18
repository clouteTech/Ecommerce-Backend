import { useState } from 'react'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { api, toApiError } from '../../services/apiClient'
import { Alert, Button, Card, Spinner, TextField } from '../../components/ui'
import { useToast } from '../../components/feedback'
import { DataTable } from '../../components/Table'
import { Chart } from '../../components/Chart'

const d = <T,>(p: Promise<{ data: T }>) => p.then((r) => r.data)
const inr = (n?: number | string | null) => (n == null ? '-' : new Intl.NumberFormat('en-IN', { style: 'currency', currency: 'INR' }).format(Number(n)))
const iso = (x: Date) => x.toISOString().slice(0, 10)
const daysAgo = (n: number) => iso(new Date(Date.now() - n * 86400000))

interface Day { date: string; ordersPlaced: number; ordersPaid: number; ordersCancelled: number; ordersDelivered: number; revenue: number; refunds: number; returnsRequested: number; ticketsOpened: number }
interface Overview { from: string; to: string; placed: number; paid: number; cancelled: number; delivered: number; revenue: number; refunds: number; returns: number; tickets: number; netRevenue: number; averageOrderValue: number; cancellationRate: number; buyers: number; repeatBuyers: number; itemFactsThrough?: string | null }

function Range({ from, to, set }: { from: string; to: string; set: (f: string, t: string) => void }) {
  return (
    <div className="flex flex-wrap items-end gap-3">
      <div className="w-44"><TextField label="From" type="date" value={from} max={to} onChange={(e) => set(e.target.value, to)} /></div>
      <div className="w-44"><TextField label="To" type="date" value={to} min={from} max={iso(new Date())} onChange={(e) => set(from, e.target.value)} /></div>
      {[['7 days', 6], ['30 days', 29], ['90 days', 89]].map(([l, n]) => <Button key={l as string} variant="secondary" onClick={() => set(daysAgo(n as number), iso(new Date()))}>{l}</Button>)}
    </div>
  )
}

export function AnalyticsAdminPage() {
  const qc = useQueryClient(); const toast = useToast(); const [from, setFrom] = useState(daysAgo(29)); const [to, setTo] = useState(iso(new Date())); const p = { from, to }
  const valid = from <= to
  const ov = useQuery({ queryKey: ['an-ov', from, to], queryFn: () => d(api.get<Overview>('/api/admin/analytics/overview', { params: p })), enabled: valid })
  const daily = useQuery({ queryKey: ['an-daily', from, to], queryFn: () => d(api.get<Day[]>('/api/admin/analytics/daily', { params: p })), enabled: valid })
  const prods = useQuery({ queryKey: ['an-prod', from, to], queryFn: () => d(api.get<{ sku: string; units: number; revenue: number; orders: number }[]>('/api/admin/analytics/products', { params: { ...p, limit: 10 } })), enabled: valid })
  const sellers = useQuery({ queryKey: ['an-sell', from, to], queryFn: () => d(api.get<{ sellerId: string; units: number; revenue: number; orders: number }[]>('/api/admin/analytics/sellers', { params: p })), enabled: valid })
  const custs = useQuery({ queryKey: ['an-cust', from, to], queryFn: () => d(api.get<{ topCustomers: { userId: string; orders: number; spend: number }[]; newBuyers: number }>('/api/admin/analytics/customers', { params: { ...p, limit: 10 } })), enabled: valid })
  const refresh = useMutation({ mutationFn: () => d(api.post('/api/admin/analytics/refresh')), onSuccess: () => { qc.invalidateQueries({ queryKey: ['an-prod'] }); qc.invalidateQueries({ queryKey: ['an-sell'] }); toast('success', 'Delivered-item figures refreshed') }, onError: (e) => toast('error', toApiError(e).message) })
  const csv = async () => { const r = await api.get('/api/admin/analytics/daily.csv', { params: p, responseType: 'blob' }); const url = URL.createObjectURL(r.data as Blob); const a = document.createElement('a'); a.href = url; a.download = `daily-metrics-${from}-${to}.csv`; a.click(); URL.revokeObjectURL(url) }
  const o = ov.data; const tile = (l: string, v: string | number | undefined, sub?: string) => <Card key={l}><p className="text-2xl font-bold">{v ?? '-'}</p><p className="text-xs text-slate-500">{l}</p>{sub && <p className="text-xs text-slate-400">{sub}</p>}</Card>
  const days = daily.data ?? []
  return (
    <div className="space-y-5">
      <div className="flex flex-wrap items-end justify-between gap-3"><div><h1 className="text-2xl font-bold text-slate-900">Analytics</h1><p className="text-sm text-slate-500">Orders, revenue, customers and products for any period (Indian calendar days).</p></div><div className="flex gap-2"><Button variant="secondary" loading={refresh.isPending} onClick={() => refresh.mutate()}>Refresh delivered items</Button><Button variant="secondary" onClick={() => void csv()} disabled={!valid}>Download CSV</Button></div></div>
      <Range from={from} to={to} set={(f, t) => { setFrom(f); setTo(t) }} />
      {!valid && <Alert>The start date must not be after the end date.</Alert>}
      {(ov.error || daily.error) && <Alert>{toApiError(ov.error ?? daily.error).message}</Alert>}
      {ov.isLoading ? <Spinner /> : o && <div className="grid gap-3 sm:grid-cols-2 lg:grid-cols-4">{[
        tile('Revenue', inr(o.revenue), 'online payments + cash on delivery'), tile('Refunds', inr(o.refunds)), tile('Net revenue', inr(o.netRevenue)), tile('Average order value', inr(o.averageOrderValue)),
        tile('Orders placed', o.placed), tile('Orders paid', o.paid), tile('Cancelled', o.cancelled, `${o.cancellationRate}% of placed`), tile('Delivered', o.delivered),
        tile('Buyers', o.buyers, `${o.repeatBuyers} bought more than once`), tile('New buyers', custs.data?.newBuyers), tile('Returns requested', o.returns), tile('Support tickets', o.tickets)]}</div>}
      <Card title="Revenue and orders by day">{daily.isLoading ? <Spinner /> : <Chart type="bar" style={{ height: 280 }} data={{ labels: days.map((x) => x.date.slice(5)), datasets: [{ type: 'bar', label: 'Revenue (INR)', data: days.map((x) => Number(x.revenue)), backgroundColor: '#6366f1', yAxisID: 'y' }, { type: 'line', label: 'Orders paid', data: days.map((x) => x.ordersPaid), borderColor: '#0f766e', yAxisID: 'y1' }, { type: 'line', label: 'Refunds (INR)', data: days.map((x) => Number(x.refunds)), borderColor: '#dc2626', yAxisID: 'y' }] }}
        options={{ responsive: true, maintainAspectRatio: false, scales: { y: { beginAtZero: true }, y1: { beginAtZero: true, position: 'right', grid: { drawOnChartArea: false } } } }} />}</Card>
      <div className="grid gap-4 lg:grid-cols-2">
        <Card title="Top products (delivered)"><DataTable loading={prods.isLoading} rows={prods.data} rowKey={(r) => r.sku} empty="Nothing delivered in this period." columns={[{ header: 'SKU', cell: (r) => <span className="font-mono text-xs">{r.sku}</span> }, { header: 'Units', cell: (r) => r.units }, { header: 'Revenue', cell: (r) => inr(r.revenue) }]} /></Card>
        <Card title="Sellers (delivered)"><DataTable loading={sellers.isLoading} rows={sellers.data} rowKey={(r) => r.sellerId} empty="Nothing delivered in this period." columns={[{ header: 'Seller', cell: (r) => <span className="font-mono text-xs">{r.sellerId.slice(-12)}</span> }, { header: 'Orders', cell: (r) => r.orders }, { header: 'Revenue', cell: (r) => inr(r.revenue) }]} /></Card>
      </div>
      <Card title="Top customers"><DataTable loading={custs.isLoading} rows={custs.data?.topCustomers} rowKey={(r) => r.userId} empty="No paid orders in this period." columns={[{ header: 'Customer', cell: (r) => <span className="font-mono text-xs">{r.userId.slice(0, 8)}</span> }, { header: 'Orders', cell: (r) => r.orders }, { header: 'Spend', cell: (r) => inr(r.spend) }]} /></Card>
      {o?.itemFactsThrough && <p className="text-xs text-slate-400">Product and seller figures include deliveries up to {new Date(o.itemFactsThrough).toLocaleString()}.</p>}
    </div>
  )
}

export function SellerAnalyticsPage() {
  const [from, setFrom] = useState(daysAgo(29)); const [to, setTo] = useState(iso(new Date())); const p = { from, to }
  const q = useQuery({ queryKey: ['an-seller', from, to], queryFn: () => d(api.get<{ revenue: number; units: number; orders: number; topProducts: { sku: string; units: number; revenue: number }[]; daily: { date: string; revenue: number; units: number }[] }>('/api/seller/analytics/dashboard', { params: p })), enabled: from <= to })
  const x = q.data
  return (
    <div className="space-y-5"><div><h1 className="text-2xl font-bold text-slate-900">Sales analytics</h1><p className="text-sm text-slate-500">Your delivered orders only.</p></div>
      <Range from={from} to={to} set={(f, t) => { setFrom(f); setTo(t) }} />
      {q.error && <Alert>{toApiError(q.error).message}</Alert>}
      {q.isLoading ? <Spinner /> : x && <>
        <div className="grid gap-3 sm:grid-cols-3"><Card><p className="text-2xl font-bold">{inr(x.revenue)}</p><p className="text-xs text-slate-500">Revenue (before commission)</p></Card><Card><p className="text-2xl font-bold">{x.orders}</p><p className="text-xs text-slate-500">Orders delivered</p></Card><Card><p className="text-2xl font-bold">{x.units}</p><p className="text-xs text-slate-500">Units sold</p></Card></div>
        <Card title="Revenue by day"><Chart type="bar" style={{ height: 240 }} data={{ labels: x.daily.map((r) => r.date.slice(5)), datasets: [{ label: 'Revenue (INR)', data: x.daily.map((r) => Number(r.revenue)), backgroundColor: '#6366f1' }] }} options={{ responsive: true, maintainAspectRatio: false, scales: { y: { beginAtZero: true } } }} /></Card>
        <Card title="Best sellers"><DataTable rows={x.topProducts} rowKey={(r) => r.sku} empty="Nothing delivered in this period." columns={[{ header: 'SKU', cell: (r) => <span className="font-mono text-xs">{r.sku}</span> }, { header: 'Units', cell: (r) => r.units }, { header: 'Revenue', cell: (r) => inr(r.revenue) }]} /></Card></>}
    </div>
  )
}
