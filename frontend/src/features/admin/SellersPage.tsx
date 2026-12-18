import { useState } from 'react'
import { useLocation, useNavigate } from 'react-router-dom'
import { useQuery } from '@tanstack/react-query'
import { sellerApi } from '../../services/sellerApi'
import { toApiError } from '../../services/apiClient'
import { Alert, Badge, Button, Card, SelectField, TextField } from '../../components/ui'
import { DataTable, Pagination } from '../../components/Table'
import { sellerTone } from '../seller/KycPage'

export const portalBase = (pathname: string) => (pathname.startsWith('/super-admin') ? '/super-admin' : '/admin')

export default function SellersPage() {
  const nav = useNavigate(); const { pathname } = useLocation()
  const [q, setQ] = useState(''); const [status, setStatus] = useState('UNDER_REVIEW'); const [page, setPage] = useState(0)
  const list = useQuery({ queryKey: ['sellers', q, status, page], queryFn: () => sellerApi.list({ q, status, page, size: 15 }), placeholderData: (p) => p })
  return (
    <div className="space-y-4">
      <div><h1 className="text-2xl font-bold text-slate-900">Sellers</h1><p className="text-sm text-slate-500">Review KYC submissions and manage seller accounts.</p></div>
      <Card>
        <div className="mb-4 grid gap-3 sm:grid-cols-2">
          <TextField label="Search" placeholder="business name or seller code" value={q} onChange={(e) => { setQ(e.target.value); setPage(0) }} />
          <SelectField label="Status" value={status} onChange={(e) => { setStatus(e.target.value); setPage(0) }}>
            <option value="">All</option><option>UNDER_REVIEW</option><option>APPROVED</option><option>RESUBMIT_REQUIRED</option><option>REJECTED</option><option>SUSPENDED</option><option>DRAFT</option>
          </SelectField>
        </div>
        {list.error && <Alert>{toApiError(list.error).message}</Alert>}
        <DataTable loading={list.isLoading} rows={list.data?.items} rowKey={(s) => s.id} empty="No sellers match your filters."
          columns={[
            { header: 'Code', cell: (s) => <span className="font-mono text-xs">{s.sellerCode}</span> },
            { header: 'Business', cell: (s) => <span className="font-medium">{s.businessName}</span> },
            { header: 'Status', cell: (s) => <Badge tone={sellerTone(s.status)}>{s.status}</Badge> },
            { header: 'Updated', cell: (s) => new Date(s.updatedAt).toLocaleDateString() },
            { header: '', cell: (s) => <Button variant="secondary" onClick={() => nav(`${portalBase(pathname)}/sellers/${s.id}`)}>{s.status === 'UNDER_REVIEW' ? 'Review' : 'View'}</Button> },
          ]} />
        {list.data && <Pagination page={page} size={15} total={list.data.total} onPage={setPage} />}
      </Card>
    </div>
  )
}
