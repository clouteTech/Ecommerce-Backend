import { useState } from 'react'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { catalogApi } from '../../services/catalogApi'
import { toApiError } from '../../services/apiClient'
import { Alert, Badge, Button, Card, SelectField, TextField } from '../../components/ui'
import { Modal, useToast } from '../../components/feedback'
import type { Category } from '../../types/catalog'

function CategoryModal({ cats, onClose }: { cats: Category[]; onClose: () => void }) {
  const qc = useQueryClient(); const toast = useToast(); const [name, setName] = useState(''); const [parentId, setParentId] = useState('')
  const m = useMutation({ mutationFn: () => catalogApi.createCategory({ name: name.trim(), parentId: parentId || undefined }), onSuccess: () => { qc.invalidateQueries({ queryKey: ['admin-categories'] }); qc.invalidateQueries({ queryKey: ['categories'] }); toast('success', 'Category created'); onClose() } })
  return (
    <Modal title="New category" onClose={onClose}>
      <form className="space-y-4" onSubmit={(e) => { e.preventDefault(); m.mutate() }}>
        {m.error && <Alert>{toApiError(m.error).message}</Alert>}
        <TextField label="Name" value={name} onChange={(e) => setName(e.target.value)} />
        <SelectField label="Parent category" value={parentId} onChange={(e) => setParentId(e.target.value)}><option value="">None (top level)</option>{cats.filter((c) => c.status === 'ACTIVE').map((c) => <option key={c.id} value={c.id}>{c.name}</option>)}</SelectField>
        <div className="flex justify-end gap-2"><Button variant="secondary" type="button" onClick={onClose}>Cancel</Button><Button type="submit" disabled={name.trim().length < 2} loading={m.isPending}>Create</Button></div>
      </form>
    </Modal>
  )
}

function Attributes({ category }: { category: Category }) {
  const qc = useQueryClient(); const toast = useToast()
  const attrs = useQuery({ queryKey: ['attr-defs', category.id], queryFn: () => catalogApi.categoryAttributes(category.id) })
  const [name, setName] = useState(''); const [type, setType] = useState('TEXT'); const [options, setOptions] = useState(''); const [required, setRequired] = useState(false)
  const refresh = () => qc.invalidateQueries({ queryKey: ['attr-defs'] })
  const add = useMutation({ mutationFn: () => catalogApi.createAttribute({ categoryId: category.id, name: name.trim(), valueType: type, options: options.split(',').map((o) => o.trim()).filter(Boolean), required, filterable: true }), onSuccess: () => { refresh(); setName(''); setOptions(''); setRequired(false); toast('success', 'Attribute added') }, onError: (e) => toast('error', toApiError(e).message) })
  const del = useMutation({ mutationFn: (id: string) => catalogApi.deleteAttribute(id), onSuccess: () => { refresh(); toast('success', 'Attribute deleted') }, onError: (e) => toast('error', toApiError(e).message) })
  return (
    <Card title={`Attributes of ${category.name}`}>
      <ul className="divide-y text-sm">{attrs.data?.map((a) => (
        <li key={a.id} className="flex items-center justify-between py-2"><span><span className="font-medium">{a.name}</span> <Badge tone="indigo">{a.valueType}</Badge>{a.required && <span className="ml-1"><Badge tone="amber">required</Badge></span>}{a.options.length > 0 && <span className="ml-2 text-xs text-slate-500">{a.options.join(', ')}</span>}
          {a.categoryId !== category.id && <span className="ml-2 text-xs text-slate-400">(inherited)</span>}</span>
          {a.categoryId === category.id && <Button variant="danger" aria-label={`Delete ${a.name}`} onClick={() => del.mutate(a.id)}>Delete</Button>}</li>))}</ul>
      {attrs.data?.length === 0 && <p className="text-sm text-slate-500">No attributes defined.</p>}
      <form className="mt-4 grid gap-3 sm:grid-cols-4 sm:items-end" onSubmit={(e) => { e.preventDefault(); add.mutate() }}>
        <TextField label="Attribute name" value={name} onChange={(e) => setName(e.target.value)} />
        <SelectField label="Type" value={type} onChange={(e) => setType(e.target.value)}><option>TEXT</option><option>NUMBER</option><option>ENUM</option></SelectField>
        <TextField label="Options (comma separated)" disabled={type !== 'ENUM'} value={options} onChange={(e) => setOptions(e.target.value)} />
        <div className="flex items-center gap-3"><label className="flex items-center gap-1 text-sm"><input type="checkbox" checked={required} onChange={(e) => setRequired(e.target.checked)} />Required</label><Button type="submit" disabled={name.trim().length < 2} loading={add.isPending}>Add</Button></div>
      </form>
    </Card>
  )
}

export default function CategoriesPage() {
  const qc = useQueryClient(); const toast = useToast()
  const cats = useQuery({ queryKey: ['admin-categories'], queryFn: catalogApi.adminCategories })
  const [creating, setCreating] = useState(false); const [selected, setSelected] = useState<Category | null>(null)
  const toggle = useMutation({ mutationFn: (c: Category) => catalogApi.updateCategory(c.id, { name: c.name, status: c.status === 'ACTIVE' ? 'INACTIVE' : 'ACTIVE' }),
    onSuccess: (c) => { qc.invalidateQueries({ queryKey: ['admin-categories'] }); qc.invalidateQueries({ queryKey: ['categories'] }); toast('success', `${c.name} is now ${c.status.toLowerCase()}`) }, onError: (e) => toast('error', toApiError(e).message) })
  const all = cats.data ?? []
  const render = (parent: string | null, depth: number): React.ReactNode => all.filter((c) => (c.parentId ?? null) === parent).map((c) => (
    <li key={c.id}>
      <div className="flex items-center justify-between rounded-lg px-2 py-2 hover:bg-slate-50" style={{ paddingLeft: 8 + depth * 20 }}>
        <span className={c.status === 'INACTIVE' ? 'text-slate-400 line-through' : 'font-medium'}>{c.name}</span>
        <span className="flex gap-2"><Button variant="secondary" onClick={() => setSelected(c)}>Attributes</Button><Button variant={c.status === 'ACTIVE' ? 'danger' : 'secondary'} loading={toggle.isPending && toggle.variables?.id === c.id} onClick={() => toggle.mutate(c)}>{c.status === 'ACTIVE' ? 'Deactivate' : 'Activate'}</Button></span>
      </div>
      <ul>{render(c.id, depth + 1)}</ul>
    </li>))
  return (
    <div className="space-y-4">
      <div className="flex flex-wrap items-center justify-between gap-2"><div><h1 className="text-2xl font-bold text-slate-900">Categories and attributes</h1><p className="text-sm text-slate-500">Control how products are organised and what details sellers must provide.</p></div><Button onClick={() => setCreating(true)}>New category</Button></div>
      {cats.error && <Alert>{toApiError(cats.error).message}</Alert>}
      <Card><ul>{render(null, 0)}</ul></Card>
      {selected && <Attributes category={selected} />}
      {creating && <CategoryModal cats={all} onClose={() => setCreating(false)} />}
    </div>
  )
}
