import { useState } from 'react'
import { useForm } from 'react-hook-form'
import { zodResolver } from '@hookform/resolvers/zod'
import { z } from 'zod'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { catalogApi } from '../../services/catalogApi'
import { toApiError } from '../../services/apiClient'
import { Alert, Badge, Button, Card, SelectField, TextField } from '../../components/ui'
import { ConfirmDialog, Modal, useToast } from '../../components/feedback'
import { DataTable, Pagination } from '../../components/Table'
import Can from '../../components/Can'
import type { ProductCard, ProductView } from '../../types/catalog'

const schema = z.object({
  sellerId: z.string(),
  title: z.string().trim().min(3, 'At least 3 characters').max(200),
  description: z.string().max(5000),
  categoryId: z.string().min(1, 'Choose a category'),
  brand: z.string().max(80),
})
type Form = z.infer<typeof schema>

function ProductForm({ existing, onClose }: { existing?: ProductView; onClose: () => void }) {
  const qc = useQueryClient(); const toast = useToast()
  const categories = useQuery({ queryKey: ['categories'], queryFn: catalogApi.categories })
  const sellers = useQuery({ queryKey: ['staff-sellers'], queryFn: catalogApi.staffSellers, enabled: !existing })
  const p = existing?.product
  const { register, handleSubmit, setError, formState: { errors } } = useForm<Form>({
    resolver: zodResolver(schema), defaultValues: { sellerId: '', title: p?.title ?? '', description: p?.description ?? '', categoryId: p?.categoryId ?? '', brand: p?.brand ?? '' } })
  const m = useMutation({
    mutationFn: (v: Form) => {
      // specifications, attributes and SEO are not edited here, so keep what the product already has
      const input = { title: v.title, description: v.description, categoryId: v.categoryId, brand: v.brand || undefined,
        specifications: p?.specifications ?? [], attributes: p?.attributes ?? {}, metaTitle: p?.seo?.metaTitle ?? undefined, metaDescription: p?.seo?.metaDescription ?? undefined }
      return p ? catalogApi.staffUpdate(p.id, input) : catalogApi.staffCreate(v.sellerId, input)
    },
    onSuccess: () => { qc.invalidateQueries({ queryKey: ['staff-products'] }); toast('success', p ? 'Product updated' : 'Draft created'); onClose() },
  })
  const submit = handleSubmit((v) => {
    if (!p && !v.sellerId) { setError('sellerId', { message: 'Choose a seller' }); return }
    m.mutate(v)
  })
  return (
    <Modal title={p ? `Edit ${p.title}` : 'New product (draft)'} onClose={onClose}>
      <form onSubmit={submit} className="space-y-4" noValidate>
        {(m.error || sellers.error || categories.error) && <Alert>{toApiError(m.error || sellers.error || categories.error).message}</Alert>}
        {!p && <SelectField label="Seller" error={errors.sellerId?.message} {...register('sellerId')}><option value="">Select an approved seller</option>{sellers.data?.map((s) => <option key={s.sellerId} value={s.sellerId}>{s.businessName} ({s.sellerCode})</option>)}</SelectField>}
        <TextField label="Title" error={errors.title?.message} {...register('title')} />
        <TextField label="Description" error={errors.description?.message} {...register('description')} />
        <SelectField label="Category" error={errors.categoryId?.message} {...register('categoryId')}><option value="">Select a category</option>{categories.data?.map((c) => <option key={c.id} value={c.id}>{c.name}</option>)}</SelectField>
        <TextField label="Brand" error={errors.brand?.message} {...register('brand')} />
        <div className="flex justify-end gap-2"><Button variant="secondary" type="button" onClick={onClose}>Cancel</Button><Button type="submit" loading={m.isPending}>Save</Button></div>
      </form>
    </Modal>
  )
}

export default function StaffProductsPage() {
  const qc = useQueryClient(); const toast = useToast()
  const [q, setQ] = useState(''); const [page, setPage] = useState(0)
  const [creating, setCreating] = useState(false)
  const [editing, setEditing] = useState<ProductView | null>(null)
  const [deleting, setDeleting] = useState<ProductCard | null>(null)
  const list = useQuery({ queryKey: ['staff-products', q, page], queryFn: () => catalogApi.adminList({ status: '', q, page, size: 15 }) })
  const open = useMutation({ mutationFn: (id: string) => catalogApi.staffProduct(id), onSuccess: setEditing, onError: (e) => toast('error', toApiError(e).message) })
  const archive = useMutation({
    mutationFn: (id: string) => catalogApi.staffArchive(id),
    onSuccess: () => { qc.invalidateQueries({ queryKey: ['staff-products'] }); toast('success', 'Product archived'); setDeleting(null) },
    onError: (e) => { toast('error', toApiError(e).message); setDeleting(null) },
  })
  const exportCsv = useMutation({
    mutationFn: catalogApi.staffExport,
    onSuccess: (blob) => {
      const url = URL.createObjectURL(blob); const a = document.createElement('a')
      a.href = url; a.download = 'products.csv'; a.click(); URL.revokeObjectURL(url)
    },
    // a blob error body cannot be read as JSON here, so the reason is stated directly
    onError: () => toast('error', 'Export refused. You may not have the PRODUCT_EXPORT permission.'),
  })
  return (
    <div className="space-y-4">
      <div className="flex flex-wrap items-center justify-between gap-2">
        <div><h1 className="text-2xl font-bold text-slate-900">Product management</h1><p className="text-sm text-slate-500">Each button needs its own permission.</p></div>
        <div className="flex gap-2">
          <Can permission="PRODUCT_EXPORT"><Button variant="secondary" loading={exportCsv.isPending} onClick={() => exportCsv.mutate()}>Export CSV</Button></Can>
          <Can permission="PRODUCT_CREATE"><Button onClick={() => setCreating(true)}>New product</Button></Can>
        </div>
      </div>
      <Card>
        <div className="mb-3 max-w-xs"><TextField label="Search title" value={q} onChange={(e) => { setQ(e.target.value); setPage(0) }} /></div>
        {list.error && <Alert>{toApiError(list.error).message}</Alert>}
        <DataTable loading={list.isLoading} rows={list.data?.items} rowKey={(r) => r.id} empty="No products."
          columns={[
            { header: 'Title', cell: (r) => r.title },
            { header: 'Brand', cell: (r) => r.brand || '-' },
            { header: 'Status', cell: (r) => <Badge>{r.status}</Badge> },
            { header: 'Created', cell: (r) => new Date(r.createdAt).toLocaleDateString() },
            { header: 'Actions', cell: (r) => (
              <div className="flex gap-2">
                {(r.status === 'DRAFT' || r.status === 'CHANGES_REQUESTED') && <Can permission="PRODUCT_UPDATE"><Button variant="ghost" onClick={() => open.mutate(r.id)}>Edit</Button></Can>}
                {r.status !== 'ARCHIVED' && r.status !== 'PENDING_APPROVAL' && <Can permission="PRODUCT_DELETE"><Button variant="danger" onClick={() => setDeleting(r)}>Delete</Button></Can>}
              </div>) },
          ]} />
        {list.data && <Pagination page={page} size={15} total={list.data.total} onPage={setPage} />}
      </Card>
      {creating && <ProductForm onClose={() => setCreating(false)} />}
      {editing && <ProductForm existing={editing} onClose={() => setEditing(null)} />}
      {deleting && <ConfirmDialog danger title="Delete product" message={`Archive "${deleting.title}"? It is removed from sale but not erased.`} confirmLabel="Delete"
        loading={archive.isPending} onConfirm={() => archive.mutate(deleting.id)} onCancel={() => setDeleting(null)} />}
    </div>
  )
}
