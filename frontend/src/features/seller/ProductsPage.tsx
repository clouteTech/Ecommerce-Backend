import { useState } from 'react'
import { useNavigate } from 'react-router-dom'
import { useQuery } from '@tanstack/react-query'
import { catalogApi, inr } from '../../services/catalogApi'
import { toApiError } from '../../services/apiClient'
import { Alert, Badge, Button, Card, SelectField, TextField } from '../../components/ui'
import { DataTable, Pagination } from '../../components/Table'
import SecureImage from '../../components/SecureImage'
import type { ProductStatus } from '../../types/catalog'

export const productTone = (s: string) => (s === 'PUBLISHED' || s === 'APPROVED' ? 'green' : s === 'REJECTED' ? 'red' : s === 'PENDING_APPROVAL' || s === 'CHANGES_REQUESTED' ? 'amber' : 'slate') as 'green' | 'red' | 'amber' | 'slate'
export const statusLabel = (s: string) => s.replace('_', ' ').toLowerCase().replace(/^\w/, (c) => c.toUpperCase())
const STATUSES: ProductStatus[] = ['DRAFT', 'PENDING_APPROVAL', 'CHANGES_REQUESTED', 'APPROVED', 'PUBLISHED', 'REJECTED', 'ARCHIVED']

export default function ProductsPage() {
  const nav = useNavigate()
  const [q, setQ] = useState(''); const [status, setStatus] = useState(''); const [page, setPage] = useState(0)
  const stats = useQuery({ queryKey: ['my-product-stats'], queryFn: catalogApi.myStats })
  const list = useQuery({ queryKey: ['my-products', q, status, page], queryFn: () => catalogApi.myList({ q, status, page, size: 10 }), placeholderData: (p) => p })
  const tiles: [string, string][] = [['draft', 'Drafts'], ['pending_approval', 'Awaiting approval'], ['changes_requested', 'Changes requested'], ['published', 'Published']]
  return (
    <div className="space-y-4">
      <div className="flex flex-wrap items-center justify-between gap-2">
        <div><h1 className="text-2xl font-bold text-slate-900">Products</h1><p className="text-sm text-slate-500">Create listings, set prices and send them for approval.</p></div>
        <Button onClick={() => nav('/seller/products/new')}>Add product</Button>
      </div>
      {stats.error && <Alert>{toApiError(stats.error).message}</Alert>}
      <div className="grid gap-3 sm:grid-cols-2 lg:grid-cols-4">{tiles.map(([k, label]) => <Card key={k}><p className="text-3xl font-bold text-slate-900">{stats.data?.[k] ?? '-'}</p><p className="text-xs text-slate-500">{label}</p></Card>)}</div>
      <Card>
        <div className="mb-4 grid gap-3 sm:grid-cols-2">
          <TextField label="Search" placeholder="product title" value={q} onChange={(e) => { setQ(e.target.value); setPage(0) }} />
          <SelectField label="Status" value={status} onChange={(e) => { setStatus(e.target.value); setPage(0) }}><option value="">All</option>{STATUSES.map((s) => <option key={s} value={s}>{statusLabel(s)}</option>)}</SelectField>
        </div>
        {list.error && <Alert>{toApiError(list.error).message}</Alert>}
        <DataTable loading={list.isLoading} rows={list.data?.items} rowKey={(p) => p.id} empty="You have no products yet. Use “Add product” to create the first one."
          columns={[
            { header: '', cell: (p) => <SecureImage path={p.primaryImageId ? `/api/seller/products/${p.id}/images/${p.primaryImageId}/file` : null} alt="" className="h-12 w-12 rounded" /> },
            { header: 'Product', cell: (p) => <div><div className="font-medium">{p.title}</div><div className="text-xs text-slate-500">{p.brand}</div></div> },
            { header: 'From', cell: (p) => inr(p.minPrice) },
            { header: 'Status', cell: (p) => <Badge tone={productTone(p.status)}>{statusLabel(p.status)}</Badge> },
            { header: '', cell: (p) => <Button variant="secondary" onClick={() => nav(`/seller/products/${p.id}`)}>Open</Button> },
          ]} />
        {list.data && <Pagination page={page} size={10} total={list.data.total} onPage={setPage} />}
      </Card>
    </div>
  )
}
