import { useRef, useState } from 'react'
import { Link, useNavigate, useParams } from 'react-router-dom'
import { useQuery, useMutation, useQueryClient } from '@tanstack/react-query'
import { catalogApi, inr } from '../../services/catalogApi'
import { toApiError } from '../../services/apiClient'
import { Alert, Badge, Button, Card, SelectField, Spinner, TextField } from '../../components/ui'
import { ConfirmDialog, useToast } from '../../components/feedback'
import SecureImage from '../../components/SecureImage'
import { productTone, statusLabel } from './ProductsPage'
import type { Attribute, ProductInput, ProductView, Spec } from '../../types/catalog'

const EDITABLE = ['DRAFT', 'CHANGES_REQUESTED']

function DetailsForm({ view, onSaved }: { view?: ProductView; onSaved: (id: string) => void }) {
  const toast = useToast(); const qc = useQueryClient()
  const cats = useQuery({ queryKey: ['categories'], queryFn: catalogApi.categories })
  const p = view?.product
  const [title, setTitle] = useState(p?.title ?? ''); const [description, setDescription] = useState(p?.description ?? ''); const [categoryId, setCategoryId] = useState(p?.categoryId ?? '')
  const [brand, setBrand] = useState(p?.brand ?? ''); const [specs, setSpecs] = useState<Spec[]>(p?.specifications ?? []); const [attrs, setAttrs] = useState<Record<string, string>>(p?.attributes ?? {})
  const [metaTitle, setMetaTitle] = useState(p?.seo?.metaTitle ?? ''); const [metaDesc, setMetaDesc] = useState(p?.seo?.metaDescription ?? '')
  const [errs, setErrs] = useState<Record<string, string>>({})
  const defs = useQuery({ queryKey: ['attr-defs', categoryId], queryFn: () => catalogApi.categoryAttributes(categoryId), enabled: !!categoryId })
  const editable = !p || EDITABLE.includes(p.status)
  const save = useMutation({
    mutationFn: (b: ProductInput) => (p ? catalogApi.update(p.id, b) : catalogApi.create(b)),
    onSuccess: (r) => { qc.invalidateQueries({ queryKey: ['my-products'] }); qc.invalidateQueries({ queryKey: ['my-product', r.id] }); toast('success', p ? 'Product saved' : 'Draft created'); onSaved(r.id) },
  })
  const submit = () => {
    const e: Record<string, string> = {}
    if (title.trim().length < 3) e.title = 'Enter a title of at least 3 characters'
    if (!categoryId) e.categoryId = 'Choose a category'
    if (description.length > 5000) e.description = 'At most 5000 characters'
    for (const d of defs.data ?? []) if (d.required && !attrs[d.name]) e[`a:${d.name}`] = `${d.name} is required`
    setErrs(e)
    if (Object.keys(e).length) return
    const cleanAttrs = Object.fromEntries(Object.entries(attrs).filter(([k, v]) => v && (defs.data ?? []).some((d) => d.name === k)))
    save.mutate({ title: title.trim(), description, categoryId, brand: brand || undefined, specifications: specs.filter((s) => s.name.trim() && s.value.trim()), attributes: cleanAttrs, metaTitle: metaTitle || undefined, metaDescription: metaDesc || undefined })
  }
  const attrField = (d: Attribute) => d.valueType === 'ENUM'
    ? <SelectField key={d.id} label={d.name + (d.required ? ' *' : '')} disabled={!editable} value={attrs[d.name] ?? ''} error={errs[`a:${d.name}`]} onChange={(e) => setAttrs({ ...attrs, [d.name]: e.target.value })}><option value="">Select</option>{d.options.map((o) => <option key={o}>{o}</option>)}</SelectField>
    : <TextField key={d.id} label={d.name + (d.required ? ' *' : '')} disabled={!editable} value={attrs[d.name] ?? ''} error={errs[`a:${d.name}`]} inputMode={d.valueType === 'NUMBER' ? 'decimal' : undefined} onChange={(e) => setAttrs({ ...attrs, [d.name]: e.target.value })} />
  return (
    <Card title="Product details">
      <form className="space-y-4" noValidate onSubmit={(e) => { e.preventDefault(); submit() }}>
        {save.error && <Alert>{toApiError(save.error).message}</Alert>}
        {!editable && <Alert kind="info">This product can only be edited while it is a draft or changes were requested. Prices can still be changed below.</Alert>}
        <TextField label="Title" disabled={!editable} value={title} error={errs.title} onChange={(e) => setTitle(e.target.value)} maxLength={200} />
        <div className="grid gap-4 sm:grid-cols-2">
          <SelectField label="Category" disabled={!editable} value={categoryId} error={errs.categoryId} onChange={(e) => { setCategoryId(e.target.value); setAttrs({}) }}>
            <option value="">Select a category</option>{cats.data?.map((c) => <option key={c.id} value={c.id}>{c.parentId ? '— ' : ''}{c.name}</option>)}</SelectField>
          <TextField label="Brand" disabled={!editable} value={brand} onChange={(e) => setBrand(e.target.value)} maxLength={80} />
        </div>
        <div><label htmlFor="desc" className="mb-1 block text-sm font-medium text-slate-700">Description</label>
          <textarea id="desc" rows={5} disabled={!editable} value={description} onChange={(e) => setDescription(e.target.value)} className="w-full rounded-lg border border-slate-300 px-3 py-2 text-sm focus:border-indigo-500 focus:outline-none focus:ring-1 focus:ring-indigo-500 disabled:bg-slate-50" maxLength={5000} />
          {errs.description && <p role="alert" className="mt-1 text-xs text-red-600">{errs.description}</p>}</div>
        {(defs.data?.length ?? 0) > 0 && <div className="grid gap-4 sm:grid-cols-2">{defs.data!.map(attrField)}</div>}
        <fieldset className="space-y-2"><legend className="text-sm font-medium text-slate-700">Specifications</legend>
          {specs.map((s, i) => (<div key={i} className="flex gap-2"><input aria-label={`Specification ${i + 1} name`} disabled={!editable} value={s.name} onChange={(e) => setSpecs(specs.map((x, j) => (j === i ? { ...x, name: e.target.value } : x)))} placeholder="Name" className="w-1/3 rounded-lg border border-slate-300 px-3 py-2 text-sm" />
            <input aria-label={`Specification ${i + 1} value`} disabled={!editable} value={s.value} onChange={(e) => setSpecs(specs.map((x, j) => (j === i ? { ...x, value: e.target.value } : x)))} placeholder="Value" className="flex-1 rounded-lg border border-slate-300 px-3 py-2 text-sm" />
            {editable && <Button type="button" variant="secondary" aria-label={`Remove specification ${i + 1}`} onClick={() => setSpecs(specs.filter((_, j) => j !== i))}>Remove</Button>}</div>))}
          {editable && <Button type="button" variant="secondary" onClick={() => setSpecs([...specs, { name: '', value: '' }])}>Add specification</Button>}</fieldset>
        <div className="grid gap-4 sm:grid-cols-2"><TextField label="SEO title" disabled={!editable} value={metaTitle} onChange={(e) => setMetaTitle(e.target.value)} maxLength={70} /><TextField label="SEO description" disabled={!editable} value={metaDesc} onChange={(e) => setMetaDesc(e.target.value)} maxLength={160} /></div>
        {editable && <Button type="submit" loading={save.isPending}>{p ? 'Save changes' : 'Create draft'}</Button>}
      </form>
    </Card>
  )
}

function Variants({ view }: { view: ProductView }) {
  const qc = useQueryClient(); const toast = useToast(); const p = view.product; const editable = EDITABLE.includes(p.status)
  const refresh = () => { qc.invalidateQueries({ queryKey: ['my-product', p.id] }) }
  const [sku, setSku] = useState(''); const [va, setVa] = useState(''); const [prices, setPrices] = useState<Record<string, string>>({}); const [del, setDel] = useState<string | null>(null)
  const add = useMutation({ mutationFn: () => catalogApi.addVariant(p.id, { sku: sku.trim(), attributes: Object.fromEntries(va.split(',').map((x) => x.split('=').map((y) => y.trim())).filter((x) => x[0] && x[1]).map((x) => [x[0], x[1]])) }), onSuccess: () => { refresh(); setSku(''); setVa(''); toast('success', 'Variant added') }, onError: (e) => toast('error', toApiError(e).message) })
  const price = useMutation({ mutationFn: (v: { id: string; price: number }) => catalogApi.setPrice(p.id, v.id, v.price), onSuccess: () => { refresh(); toast('success', 'Price saved') }, onError: (e) => toast('error', toApiError(e).message) })
  const remove = useMutation({ mutationFn: (id: string) => catalogApi.deleteVariant(p.id, id), onSuccess: () => { refresh(); setDel(null); toast('success', 'Variant removed') }, onError: (e) => { setDel(null); toast('error', toApiError(e).message) } })
  const setP = (id: string) => { const n = Number(prices[id]); if (!(n > 0) || Math.round(n * 100) !== n * 100) { toast('error', 'Enter a price greater than 0 with at most 2 decimals'); return } price.mutate({ id, price: n }) }
  return (
    <Card title="Variants and prices">
      <ul className="divide-y">{view.variants.map(({ variant: v, offer }) => (
        <li key={v.id} className="flex flex-wrap items-center justify-between gap-3 py-3">
          <div><div className="font-mono text-sm">{v.sku}</div><div className="text-xs text-slate-500">{Object.entries(v.attributes).map(([k, x]) => `${k}: ${x}`).join(' · ') || 'No attributes'}</div></div>
          <div className="flex items-end gap-2"><div className="text-sm text-slate-600">Current {inr(offer?.price)}</div>
            <input aria-label={`Price for ${v.sku}`} inputMode="decimal" placeholder="New price" value={prices[v.id] ?? ''} onChange={(e) => setPrices({ ...prices, [v.id]: e.target.value })} className="w-28 rounded-lg border border-slate-300 px-3 py-2 text-sm" />
            <Button variant="secondary" aria-label={`Save price for ${v.sku}`} loading={price.isPending} onClick={() => setP(v.id)}>Save price</Button>
            {editable && <Button variant="danger" aria-label={`Remove ${v.sku}`} onClick={() => setDel(v.id)}>Remove</Button>}</div>
        </li>))}</ul>
      {view.variants.length === 0 && <p className="text-sm text-slate-500">No variants yet. Add at least one with a price.</p>}
      {editable && (<form className="mt-4 grid gap-3 sm:grid-cols-[1fr_2fr_auto] sm:items-end" onSubmit={(e) => { e.preventDefault(); add.mutate() }}>
        <TextField label="SKU" value={sku} onChange={(e) => setSku(e.target.value)} hint="Letters, digits and -" />
        <TextField label="Attributes" value={va} onChange={(e) => setVa(e.target.value)} hint="e.g. Color=Black, Size=M" />
        <Button type="submit" disabled={sku.trim().length < 3} loading={add.isPending}>Add variant</Button></form>)}
      {del && <ConfirmDialog danger title="Remove variant" message="Remove this variant and its price?" confirmLabel="Remove" loading={remove.isPending} onConfirm={() => remove.mutate(del)} onCancel={() => setDel(null)} />}
    </Card>
  )
}

function Images({ view }: { view: ProductView }) {
  const qc = useQueryClient(); const toast = useToast(); const p = view.product; const editable = EDITABLE.includes(p.status); const input = useRef<HTMLInputElement>(null)
  const refresh = () => qc.invalidateQueries({ queryKey: ['my-product', p.id] })
  const up = useMutation({ mutationFn: (f: File) => catalogApi.uploadImage(p.id, f), onSuccess: () => { refresh(); toast('success', 'Image uploaded') }, onError: (e) => toast('error', toApiError(e).message) })
  const del = useMutation({ mutationFn: (id: string) => catalogApi.deleteImage(p.id, id), onSuccess: () => { refresh(); toast('success', 'Image deleted') }, onError: (e) => toast('error', toApiError(e).message) })
  const prim = useMutation({ mutationFn: (id: string) => catalogApi.setPrimary(p.id, id), onSuccess: () => { refresh(); toast('success', 'Primary image changed') }, onError: (e) => toast('error', toApiError(e).message) })
  const pick = (f?: File) => { if (!f) return; if (f.size > 5 * 1024 * 1024) return toast('error', 'Images can be at most 5 MB'); if (!/\.(png|jpe?g|webp)$/i.test(f.name)) return toast('error', 'Only PNG, JPEG or WebP images are accepted'); up.mutate(f) }
  return (
    <Card title="Images">
      <div className="flex flex-wrap gap-4">{view.images.map((i) => (
        <figure key={i.id} className="w-32 space-y-1">
          <SecureImage path={`/api/seller/products/${p.id}/images/${i.id}/file`} alt="Product image" className="h-32 w-32 rounded-lg border border-slate-200" />
          <figcaption className="flex flex-col gap-1 text-xs">{i.primary ? <Badge tone="green">Primary</Badge> : editable && <button className="text-indigo-600 hover:underline" onClick={() => prim.mutate(i.id)}>Make primary</button>}
            {editable && <button className="text-left text-red-600 hover:underline" onClick={() => del.mutate(i.id)}>Delete</button>}</figcaption></figure>))}</div>
      {view.images.length === 0 && <p className="text-sm text-slate-500">No images yet. At least one is required.</p>}
      {editable && (<div className="mt-3"><input ref={input} type="file" accept="image/png,image/jpeg,image/webp" className="sr-only" aria-label="Product image file" onChange={(e) => { pick(e.target.files?.[0]); e.target.value = '' }} />
        <Button variant="secondary" loading={up.isPending} onClick={() => input.current?.click()}>Upload image</Button><span className="ml-2 text-xs text-slate-500">PNG, JPEG or WebP, up to 5 MB, max 8 images</span></div>)}
    </Card>
  )
}

export default function ProductEditPage() {
  const { id } = useParams(); const nav = useNavigate(); const qc = useQueryClient(); const toast = useToast(); const isNew = !id || id === 'new'
  const q = useQuery({ queryKey: ['my-product', id], queryFn: () => catalogApi.myProduct(id!), enabled: !isNew })
  const act = useMutation({ mutationFn: (a: 'submit' | 'publish' | 'unpublish' | 'archive') => catalogApi.lifecycle(id!, a),
    onSuccess: (p, a) => { qc.invalidateQueries({ queryKey: ['my-product', id] }); qc.invalidateQueries({ queryKey: ['my-products'] }); qc.invalidateQueries({ queryKey: ['my-product-stats'] }); toast('success', a === 'submit' ? 'Submitted for approval' : `Product is now ${statusLabel(p.status)}`) },
    onError: (e) => toast('error', toApiError(e).message) })
  const [archive, setArchive] = useState(false)
  if (isNew) return <div className="space-y-4"><Link to="/seller/products" className="text-sm text-indigo-600 hover:underline">← Products</Link><h1 className="text-2xl font-bold text-slate-900">New product</h1><DetailsForm onSaved={(pid) => nav(`/seller/products/${pid}`, { replace: true })} /></div>
  if (q.isLoading) return <Spinner />
  if (q.error || !q.data) return <Alert>{q.error ? toApiError(q.error).message : 'Not found'}</Alert>
  const v = q.data; const p = v.product
  return (
    <div className="space-y-5">
      <div><Link to="/seller/products" className="text-sm text-indigo-600 hover:underline">← Products</Link>
        <div className="mt-1 flex flex-wrap items-center justify-between gap-2"><h1 className="text-2xl font-bold text-slate-900">{p.title}</h1><Badge tone={productTone(p.status)}>{statusLabel(p.status)}</Badge></div></div>
      {p.status === 'CHANGES_REQUESTED' && <Alert>A moderator asked for changes: {p.moderationRemarks}</Alert>}
      {p.status === 'REJECTED' && <Alert>This product was rejected: {p.moderationRemarks}</Alert>}
      {p.status === 'PENDING_APPROVAL' && <Alert kind="info">Waiting for moderator review.</Alert>}
      <DetailsForm key={p.version} view={v} onSaved={() => undefined} />
      <Variants view={v} /><Images view={v} />
      <Card title="Publishing">
        <div className="flex flex-wrap gap-2">
          {EDITABLE.includes(p.status) && <Button loading={act.isPending} onClick={() => act.mutate('submit')}>Submit for approval</Button>}
          {p.status === 'APPROVED' && <Button loading={act.isPending} onClick={() => act.mutate('publish')}>Publish</Button>}
          {p.status === 'PUBLISHED' && <><Link to={`/shop/products/${p.id}`} className="rounded-lg border border-slate-300 px-4 py-2.5 text-sm font-semibold text-slate-700">View in shop</Link><Button variant="secondary" loading={act.isPending} onClick={() => act.mutate('unpublish')}>Unpublish</Button></>}
          {!['PENDING_APPROVAL', 'ARCHIVED'].includes(p.status) && <Button variant="danger" onClick={() => setArchive(true)}>Archive</Button>}
        </div>
        <ol className="mt-4 space-y-2 text-sm">{[...p.history].reverse().map((h, i) => <li key={i} className="border-l-2 border-indigo-200 pl-3"><div className="font-medium">{h.fromStatus ? `${h.fromStatus} → ${h.toStatus}` : h.toStatus}</div><div className="text-slate-600">{h.reason}</div><div className="text-xs text-slate-400">{new Date(h.at).toLocaleString()}</div></li>)}</ol>
      </Card>
      {archive && <ConfirmDialog danger title="Archive product" message="Archived products are removed from the shop and cannot be edited." confirmLabel="Archive" onConfirm={() => { act.mutate('archive'); setArchive(false) }} onCancel={() => setArchive(false)} />}
    </div>
  )
}
