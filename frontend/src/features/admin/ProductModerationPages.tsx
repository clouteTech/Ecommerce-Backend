import { useState } from 'react'
import { Link, useLocation, useNavigate, useParams } from 'react-router-dom'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { catalogApi, inr } from '../../services/catalogApi'
import { api, toApiError } from '../../services/apiClient'
import { Alert, Badge, Button, Card, SelectField, Spinner, TextField } from '../../components/ui'
import { Modal, useToast } from '../../components/feedback'
import { DataTable, Pagination } from '../../components/Table'
import SecureImage from '../../components/SecureImage'
import { productTone, statusLabel } from '../seller/ProductsPage'
import { portalBase } from './SellersPage'

const STATUSES = ['PENDING_APPROVAL', 'CHANGES_REQUESTED', 'APPROVED', 'PUBLISHED', 'REJECTED', 'ARCHIVED']

export function ProductQueuePage() {
  const nav = useNavigate(); const { pathname } = useLocation(); const base = portalBase(pathname)
  const [q, setQ] = useState(''); const [status, setStatus] = useState('PENDING_APPROVAL'); const [page, setPage] = useState(0)
  const stats = useQuery({ queryKey: ['admin-product-stats'], queryFn: catalogApi.adminStats })
  const list = useQuery({ queryKey: ['admin-products', q, status, page], queryFn: () => catalogApi.adminList({ q, status, page, size: 12 }), placeholderData: (p) => p })
  const tiles: [string, string][] = [['pending_approval', 'Pending review'], ['changes_requested', 'Changes requested'], ['published', 'Published'], ['rejected', 'Rejected']]
  return (
    <div className="space-y-4">
      <div><h1 className="text-2xl font-bold text-slate-900">Products</h1><p className="text-sm text-slate-500">Review seller listings before they go live.</p></div>
      <div className="grid gap-3 sm:grid-cols-2 lg:grid-cols-4">{tiles.map(([k, l]) => <Card key={k}><p className="text-3xl font-bold text-slate-900">{stats.data?.[k] ?? '-'}</p><p className="text-xs text-slate-500">{l}</p></Card>)}</div>
      <Card>
        <div className="mb-4 grid gap-3 sm:grid-cols-2">
          <TextField label="Search" placeholder="product title" value={q} onChange={(e) => { setQ(e.target.value); setPage(0) }} />
          <SelectField label="Status" value={status} onChange={(e) => { setStatus(e.target.value); setPage(0) }}><option value="">All (except drafts)</option>{STATUSES.map((s) => <option key={s} value={s}>{statusLabel(s)}</option>)}</SelectField>
        </div>
        {list.error && <Alert>{toApiError(list.error).message}</Alert>}
        <DataTable loading={list.isLoading} rows={list.data?.items} rowKey={(p) => p.id} empty="No products match your filters."
          columns={[
            { header: '', cell: (p) => <SecureImage path={p.primaryImageId ? `/api/admin/products/${p.id}/images/${p.primaryImageId}/file` : null} alt="" className="h-12 w-12 rounded" /> },
            { header: 'Product', cell: (p) => <div><div className="font-medium">{p.title}</div><div className="text-xs text-slate-500">{p.brand}</div></div> },
            { header: 'From', cell: (p) => inr(p.minPrice) },
            { header: 'Status', cell: (p) => <Badge tone={productTone(p.status)}>{statusLabel(p.status)}</Badge> },
            { header: 'Updated', cell: (p) => new Date(p.createdAt).toLocaleDateString() },
            { header: '', cell: (p) => <Button variant="secondary" onClick={() => nav(`${base}/products/${p.id}`)}>{p.status === 'PENDING_APPROVAL' ? 'Review' : 'View'}</Button> },
          ]} />
        {list.data && <Pagination page={page} size={12} total={list.data.total} onPage={setPage} />}
      </Card>
    </div>
  )
}

type Action = 'APPROVED' | 'REJECTED' | 'CHANGES_REQUESTED' | 'TAKEDOWN' | 'RESTORE'
const TITLE: Record<Action, string> = { APPROVED: 'Approve product', REJECTED: 'Reject product', CHANGES_REQUESTED: 'Request changes', TAKEDOWN: 'Take down product', RESTORE: 'Restore product' }

/** Administrators classify a product for tax; the class must have an active rate (see Tax rates). */
function TaxClassCard({ productId, current }: { productId: string; current: string }) {
  const qc = useQueryClient(); const toast = useToast(); const [cls, setCls] = useState(current)
  const m = useMutation({ mutationFn: () => api.put(`/api/admin/products/${productId}/tax-class`, { taxClass: cls.trim().toUpperCase() }), onSuccess: () => { qc.invalidateQueries({ queryKey: ['admin-product', productId] }); toast('success', 'Tax class saved') }, onError: (e) => toast('error', toApiError(e).message) })
  return <Card title="Tax class"><div className="flex flex-wrap items-end gap-3"><div className="w-48"><SelectField label="Class" value={cls} onChange={(e) => setCls(e.target.value)}>{Array.from(new Set(['STANDARD', 'REDUCED', 'ZERO', current])).map((c) => <option key={c}>{c}</option>)}</SelectField></div><Button loading={m.isPending} disabled={cls === current} onClick={() => m.mutate()}>Save</Button></div><p className="mt-2 text-xs text-slate-500">Decides which rate applies to this product on new orders. Existing orders keep the rate they were placed with.</p></Card>
}

export function ProductReviewPage() {
  const { id = '' } = useParams(); const { pathname } = useLocation(); const qc = useQueryClient(); const toast = useToast()
  const q = useQuery({ queryKey: ['admin-product', id], queryFn: () => catalogApi.adminProduct(id) })
  const [action, setAction] = useState<Action | null>(null); const [remarks, setRemarks] = useState('')
  const close = () => { setAction(null); setRemarks('') }
  const run = useMutation({
    mutationFn: () => action === 'TAKEDOWN' || action === 'RESTORE' ? catalogApi.setLive(id, { live: action === 'RESTORE', reason: remarks.trim() }) : catalogApi.decide(id, { decision: action as 'APPROVED' | 'REJECTED' | 'CHANGES_REQUESTED', remarks: remarks.trim() || undefined }),
    onSuccess: (p) => { qc.invalidateQueries({ queryKey: ['admin-product', id] }); qc.invalidateQueries({ queryKey: ['admin-products'] }); qc.invalidateQueries({ queryKey: ['admin-product-stats'] }); toast('success', `Product is now ${statusLabel(p.status)}`); close() },
  })
  if (q.isLoading) return <Spinner />
  if (q.error || !q.data) return <Alert>{q.error ? toApiError(q.error).message : 'Not found'}</Alert>
  const { product: p, category, variants, images } = q.data
  const needs = action !== 'APPROVED'
  return (
    <div className="space-y-5">
      <div><Link to={`${portalBase(pathname)}/products`} className="text-sm text-indigo-600 hover:underline">← All products</Link>
        <div className="mt-1 flex flex-wrap items-center justify-between gap-2"><h1 className="text-2xl font-bold text-slate-900">{p.title}</h1><Badge tone={productTone(p.status)}>{statusLabel(p.status)}</Badge></div></div>
      <div className="grid gap-4 md:grid-cols-2">
        <Card title="Images"><div className="flex flex-wrap gap-3">{images.map((i) => <SecureImage key={i.id} path={`/api/admin/products/${p.id}/images/${i.id}/file`} alt="Product" className="h-32 w-32 rounded-lg border" />)}{images.length === 0 && <p className="text-sm text-slate-500">No images.</p>}</div></Card>
        <TaxClassCard productId={p.id} current={p.taxClass ?? 'STANDARD'} />
        <Card title="Listing">
          <dl className="space-y-2 text-sm">
            <div className="flex justify-between"><dt className="text-slate-500">Category</dt><dd>{category?.name}</dd></div>
            <div className="flex justify-between"><dt className="text-slate-500">Brand</dt><dd>{p.brand ?? '-'}</dd></div>
            <div className="flex justify-between"><dt className="text-slate-500">Seller id</dt><dd className="font-mono text-xs">{p.sellerId}</dd></div>
            <div className="flex justify-between"><dt className="text-slate-500">SEO slug</dt><dd className="font-mono text-xs">{p.seo?.slug}</dd></div>
          </dl>
          <p className="mt-3 whitespace-pre-line text-sm text-slate-700">{p.description}</p>
          {p.specifications.length > 0 && <ul className="mt-2 text-sm text-slate-600">{p.specifications.map((s) => <li key={s.name}>{s.name}: {s.value}</li>)}</ul>}
          {Object.keys(p.attributes).length > 0 && <div className="mt-2 flex flex-wrap gap-2">{Object.entries(p.attributes).map(([k, v]) => <Badge key={k} tone="indigo">{k}: {v}</Badge>)}</div>}
        </Card>
      </div>
      <Card title="Variants and prices"><ul className="divide-y text-sm">{variants.map(({ variant: v, offer }) => <li key={v.id} className="flex justify-between py-2"><span><span className="font-mono">{v.sku}</span> <span className="text-slate-500">{Object.entries(v.attributes).map(([k, x]) => `${k}: ${x}`).join(' · ')}</span></span><span className="font-semibold">{inr(offer?.price)}</span></li>)}</ul></Card>
      <div className="flex flex-wrap gap-2">
        {p.status === 'PENDING_APPROVAL' && <><Button onClick={() => setAction('APPROVED')}>Approve</Button><Button variant="secondary" onClick={() => setAction('CHANGES_REQUESTED')}>Request changes</Button><Button variant="danger" onClick={() => setAction('REJECTED')}>Reject</Button></>}
        {p.status === 'PUBLISHED' && <Button variant="danger" onClick={() => setAction('TAKEDOWN')}>Take down</Button>}
        {p.status === 'APPROVED' && <Button onClick={() => setAction('RESTORE')}>Publish now</Button>}
      </div>
      <Card title="Audit trail"><ol className="space-y-2 text-sm">{[...p.history].reverse().map((h, i) => <li key={i} className="border-l-2 border-indigo-200 pl-3"><div className="font-medium">{h.fromStatus ? `${h.fromStatus} → ${h.toStatus}` : h.toStatus}</div><div className="text-slate-600">{h.reason}</div><div className="text-xs text-slate-400">{new Date(h.at).toLocaleString()}</div></li>)}</ol></Card>
      {action && (<Modal title={TITLE[action]} onClose={close}><div className="space-y-4">
        {run.error && <Alert>{toApiError(run.error).message}</Alert>}
        <TextField label={needs ? 'Reason / remarks (shown to the seller)' : 'Remarks (optional)'} value={remarks} onChange={(e) => setRemarks(e.target.value)} maxLength={300} />
        <div className="flex justify-end gap-2"><Button variant="secondary" onClick={close}>Cancel</Button><Button variant={action === 'REJECTED' || action === 'TAKEDOWN' ? 'danger' : 'primary'} disabled={needs && remarks.trim().length < 3} loading={run.isPending} onClick={() => run.mutate()}>{TITLE[action]}</Button></div></div></Modal>)}
    </div>
  )
}
