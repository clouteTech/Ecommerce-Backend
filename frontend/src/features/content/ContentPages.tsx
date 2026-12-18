import { useState } from 'react'
import { Link, useParams } from 'react-router-dom'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { api, toApiError } from '../../services/apiClient'
import StoreLayout from '../../layouts/StoreLayout'
import { Alert, Badge, Button, Card, SelectField, Spinner, TextField } from '../../components/ui'
import { Modal, useToast } from '../../components/feedback'
import { DataTable } from '../../components/Table'

const d = <T,>(p: Promise<{ data: T }>) => p.then((r) => r.data)
const when = (v?: string | null) => (v ? new Date(v).toLocaleString() : '-')
interface Page { id: string; slug: string; title: string; body?: string | null; status: string; publishedAt?: string | null; updatedAt: string }
export interface Banner { id: string; title: string; subtitle?: string | null; imageUrl?: string | null; linkUrl?: string | null; placement: string; status: string; startsAt?: string | null; endsAt?: string | null; sortOrder: number }
interface Campaign { id: string; name: string; description?: string | null; status: string; startsAt?: string | null; endsAt?: string | null; productIds: string[] }

// ---------------- public ----------------
/** Published banners for one placement; renders nothing when there are none (or the content service is down). */
export function Banners({ placement }: { placement: 'HOME_HERO' | 'HOME_STRIP' | 'SHOP_TOP' }) {
  const q = useQuery({ queryKey: ['banners', placement], queryFn: () => d(api.get<Banner[]>('/api/content/banners', { params: { placement } })), staleTime: 60_000, retry: false })
  if (!q.data?.length) return null
  return (
    <div className="mb-6 grid gap-3 sm:grid-cols-2" aria-label="Promotions">{q.data.map((b) => {
      const inner = <div className="flex h-full items-center gap-4 overflow-hidden rounded-xl bg-indigo-600 p-4 text-white">{b.imageUrl && <img src={b.imageUrl} alt="" className="h-16 w-16 rounded-lg object-cover" referrerPolicy="no-referrer" />}<div><p className="font-semibold">{b.title}</p>{b.subtitle && <p className="text-sm text-indigo-100">{b.subtitle}</p>}</div></div>
      return b.linkUrl ? (b.linkUrl.startsWith('/') ? <Link key={b.id} to={b.linkUrl}>{inner}</Link> : <a key={b.id} href={b.linkUrl} rel="noopener noreferrer">{inner}</a>) : <div key={b.id}>{inner}</div>
    })}</div>
  )
}

export function PublicContentPage() {
  const { slug } = useParams(); const q = useQuery({ queryKey: ['content-page', slug], queryFn: () => d(api.get<Page>(`/api/content/pages/${slug}`)), retry: false })
  return (
    <StoreLayout>
      {q.isLoading ? <Spinner /> : q.error || !q.data ? <Alert>This page is not available.</Alert> : (
        <article className="mx-auto max-w-3xl"><h1 className="mb-4 text-2xl font-bold text-slate-900">{q.data.title}</h1>
          {(q.data.body ?? '').split(/\n{2,}/).map((para, i) => <p key={i} className="mb-3 whitespace-pre-wrap text-slate-700">{para}</p>)}
          <p className="mt-6 text-xs text-slate-400">Updated {when(q.data.updatedAt)}</p></article>)}
    </StoreLayout>
  )
}

/** Footer links to published pages. */
export function ContentLinks() {
  const q = useQuery({ queryKey: ['content-pages'], queryFn: () => d(api.get<Page[]>('/api/content/pages')), staleTime: 300_000, retry: false })
  if (!q.data?.length) return null
  return <nav aria-label="Information" className="mb-2 flex flex-wrap justify-center gap-4">{q.data.map((p) => <Link key={p.id} to={`/pages/${p.slug}`} className="hover:text-indigo-600">{p.title}</Link>)}</nav>
}

// ---------------- management ----------------
type Kind = 'pages' | 'banners' | 'campaigns'
const STATUS_TONE = { DRAFT: 'amber', PUBLISHED: 'green', ARCHIVED: 'slate' } as const

function History({ kind, id, onClose }: { kind: Kind; id: string; onClose: () => void }) {
  const q = useQuery({ queryKey: ['content-history', kind, id], queryFn: () => d(api.get<{ action: string; actor: string; note?: string; createdAt: string }[]>(`/api/admin/content/${kind}/${id}/history`)) })
  return <Modal title="Publication history" onClose={onClose}>{q.isLoading ? <Spinner /> : <ul className="space-y-1 text-sm">{q.data?.map((e, i) => <li key={i}>{when(e.createdAt)} · <b>{e.action.toLowerCase()}</b> <span className="font-mono text-xs text-slate-500">{e.actor.slice(0, 8)}</span></li>)}</ul>}</Modal>
}

function useStatus(kind: Kind) {
  const qc = useQueryClient(); const toast = useToast()
  return useMutation({ mutationFn: (v: { id: string; status: string }) => d(api.put(`/api/admin/content/${kind}/${v.id}/status`, { status: v.status })), onSuccess: () => { qc.invalidateQueries({ queryKey: ['content-admin', kind] }); qc.invalidateQueries({ queryKey: ['banners'] }); toast('success', 'Saved') }, onError: (e) => toast('error', toApiError(e).message) })
}
const Actions = ({ status, id, kind, onHistory }: { status: string; id: string; kind: Kind; onHistory: () => void }) => {
  const m = useStatus(kind)
  return <div className="flex flex-wrap gap-1">{status !== 'PUBLISHED' && <Button variant="secondary" loading={m.isPending} onClick={() => m.mutate({ id, status: 'PUBLISHED' })}>Publish</Button>}{status === 'PUBLISHED' && <Button variant="secondary" onClick={() => m.mutate({ id, status: 'DRAFT' })}>Unpublish</Button>}{status !== 'ARCHIVED' && <Button variant="secondary" onClick={() => m.mutate({ id, status: 'ARCHIVED' })}>Archive</Button>}<Button variant="secondary" onClick={onHistory}>History</Button></div>
}

function PagesTab() {
  const qc = useQueryClient(); const toast = useToast(); const [status, setStatus] = useState(''); const [edit, setEdit] = useState<Partial<Page> | null>(null); const [hist, setHist] = useState<string | null>(null)
  const q = useQuery({ queryKey: ['content-admin', 'pages', status], queryFn: () => d(api.get<Page[]>('/api/admin/content/pages', { params: { status: status || undefined } })) })
  const save = useMutation({ mutationFn: (p: Partial<Page>) => p.id ? d(api.put(`/api/admin/content/pages/${p.id}`, { title: p.title, body: p.body })) : d(api.post('/api/admin/content/pages', { slug: p.slug, title: p.title, body: p.body })), onSuccess: () => { qc.invalidateQueries({ queryKey: ['content-admin', 'pages'] }); toast('success', 'Saved'); setEdit(null) } })
  const ok = !!edit && (edit.id || /^[a-z0-9][a-z0-9-]{1,59}$/.test(edit.slug ?? '')) && (edit.title ?? '').trim().length >= 2 && (edit.body ?? '').trim().length >= 10
  return (
    <Card><div className="mb-3 flex items-end justify-between gap-3"><div className="w-48"><SelectField label="Status" value={status} onChange={(e) => setStatus(e.target.value)}><option value="">All</option><option>DRAFT</option><option>PUBLISHED</option><option>ARCHIVED</option></SelectField></div><Button onClick={() => setEdit({ title: '', body: '', slug: '' })}>New page</Button></div>
      {q.error && <Alert>{toApiError(q.error).message}</Alert>}
      <DataTable loading={q.isLoading} rows={q.data} rowKey={(r) => r.id} empty="No pages." columns={[{ header: 'Page', cell: (r) => <div><b>{r.title}</b><div className="font-mono text-xs text-slate-500">/pages/{r.slug}</div></div> }, { header: 'Status', cell: (r) => <Badge tone={STATUS_TONE[r.status as keyof typeof STATUS_TONE]}>{r.status.toLowerCase()}</Badge> }, { header: 'Updated', cell: (r) => <span className="text-xs">{when(r.updatedAt)}</span> },
        { header: '', cell: (r) => <div className="flex flex-wrap gap-1"><Button variant="secondary" onClick={() => setEdit(r)} aria-label={`Edit ${r.title}`}>Edit</Button><Actions status={r.status} id={r.id} kind="pages" onHistory={() => setHist(r.id)} /></div> }]} />
      {edit && <Modal title={edit.id ? 'Edit page' : 'New page'} onClose={() => setEdit(null)} wide><form className="space-y-3" onSubmit={(e) => { e.preventDefault(); save.mutate(edit) }}>{save.error && <Alert>{toApiError(save.error).message}</Alert>}
        {!edit.id && <TextField label="Address (letters, digits and -)" value={edit.slug ?? ''} onChange={(e) => setEdit({ ...edit, slug: e.target.value })} hint="The page will be at /pages/<address>" />}
        <TextField label="Title" value={edit.title ?? ''} onChange={(e) => setEdit({ ...edit, title: e.target.value })} maxLength={120} />
        <label className="block text-sm font-medium text-slate-700">Text (blank line starts a new paragraph)<textarea className="mt-1 w-full rounded-lg border border-slate-300 px-3 py-2 text-sm" rows={10} maxLength={20000} value={edit.body ?? ''} onChange={(e) => setEdit({ ...edit, body: e.target.value })} /></label>
        <div className="flex justify-end gap-2"><Button type="button" variant="secondary" onClick={() => setEdit(null)}>Cancel</Button><Button type="submit" loading={save.isPending} disabled={!ok}>Save</Button></div></form></Modal>}
      {hist && <History kind="pages" id={hist} onClose={() => setHist(null)} />}</Card>
  )
}

const toLocal = (v?: string | null) => (v ? new Date(new Date(v).getTime() - new Date().getTimezoneOffset() * 60000).toISOString().slice(0, 16) : '')
const fromLocal = (v?: string) => (v ? new Date(v).toISOString() : undefined)

function BannersTab() {
  const qc = useQueryClient(); const toast = useToast(); const [edit, setEdit] = useState<Partial<Banner> | null>(null); const [hist, setHist] = useState<string | null>(null)
  const q = useQuery({ queryKey: ['content-admin', 'banners'], queryFn: () => d(api.get<Banner[]>('/api/admin/content/banners')) })
  const save = useMutation({ mutationFn: (b: Partial<Banner>) => { const body = { title: b.title, subtitle: b.subtitle || undefined, imageUrl: b.imageUrl || undefined, linkUrl: b.linkUrl || undefined, placement: b.placement, startsAt: fromLocal(b.startsAt ?? undefined), endsAt: fromLocal(b.endsAt ?? undefined), sortOrder: Number(b.sortOrder ?? 0) }; return b.id ? d(api.put(`/api/admin/content/banners/${b.id}`, body)) : d(api.post('/api/admin/content/banners', body)) }, onSuccess: () => { qc.invalidateQueries({ queryKey: ['content-admin', 'banners'] }); toast('success', 'Saved'); setEdit(null) } })
  const ok = !!edit && (edit.title ?? '').trim().length >= 2 && !!edit.placement
  return (
    <Card><div className="mb-3 flex justify-end"><Button onClick={() => setEdit({ title: '', placement: 'HOME_STRIP', sortOrder: 0 })}>New banner</Button></div>
      {q.error && <Alert>{toApiError(q.error).message}</Alert>}
      <DataTable loading={q.isLoading} rows={q.data} rowKey={(r) => r.id} empty="No banners." columns={[{ header: 'Banner', cell: (r) => <div><b>{r.title}</b><div className="text-xs text-slate-500">{r.subtitle}</div></div> }, { header: 'Where', cell: (r) => r.placement.replace('_', ' ').toLowerCase() }, { header: 'Shown', cell: (r) => <span className="text-xs">{r.startsAt || r.endsAt ? `${when(r.startsAt)} → ${when(r.endsAt)}` : 'always'}</span> }, { header: 'Status', cell: (r) => <Badge tone={STATUS_TONE[r.status as keyof typeof STATUS_TONE]}>{r.status.toLowerCase()}</Badge> },
        { header: '', cell: (r) => <div className="flex flex-wrap gap-1"><Button variant="secondary" onClick={() => setEdit({ ...r, startsAt: toLocal(r.startsAt), endsAt: toLocal(r.endsAt) })} aria-label={`Edit ${r.title}`}>Edit</Button><Actions status={r.status} id={r.id} kind="banners" onHistory={() => setHist(r.id)} /></div> }]} />
      {edit && <Modal title={edit.id ? 'Edit banner' : 'New banner'} onClose={() => setEdit(null)}><form className="space-y-3" onSubmit={(e) => { e.preventDefault(); save.mutate(edit) }}>{save.error && <Alert>{toApiError(save.error).message}</Alert>}
        <TextField label="Title" value={edit.title ?? ''} onChange={(e) => setEdit({ ...edit, title: e.target.value })} maxLength={100} /><TextField label="Subtitle" value={edit.subtitle ?? ''} onChange={(e) => setEdit({ ...edit, subtitle: e.target.value })} maxLength={200} />
        <TextField label="Image address" value={edit.imageUrl ?? ''} onChange={(e) => setEdit({ ...edit, imageUrl: e.target.value })} hint="https://… or a path on this site" /><TextField label="Link" value={edit.linkUrl ?? ''} onChange={(e) => setEdit({ ...edit, linkUrl: e.target.value })} hint="/shop?categoryId=… or https://…" />
        <SelectField label="Placement" value={edit.placement ?? 'HOME_STRIP'} onChange={(e) => setEdit({ ...edit, placement: e.target.value })}><option value="HOME_HERO">Home (top)</option><option value="HOME_STRIP">Home (strip)</option><option value="SHOP_TOP">Shop (top)</option></SelectField>
        <div className="grid gap-3 sm:grid-cols-2"><TextField label="Show from" type="datetime-local" value={edit.startsAt ?? ''} onChange={(e) => setEdit({ ...edit, startsAt: e.target.value })} /><TextField label="Show until" type="datetime-local" value={edit.endsAt ?? ''} onChange={(e) => setEdit({ ...edit, endsAt: e.target.value })} /></div>
        <TextField label="Order (0 first)" value={String(edit.sortOrder ?? 0)} onChange={(e) => setEdit({ ...edit, sortOrder: Number(e.target.value) })} inputMode="numeric" />
        <div className="flex justify-end gap-2"><Button type="button" variant="secondary" onClick={() => setEdit(null)}>Cancel</Button><Button type="submit" loading={save.isPending} disabled={!ok}>Save</Button></div></form></Modal>}
      {hist && <History kind="banners" id={hist} onClose={() => setHist(null)} />}</Card>
  )
}

function CampaignsTab() {
  const qc = useQueryClient(); const toast = useToast(); const [edit, setEdit] = useState<(Partial<Campaign> & { ids?: string }) | null>(null); const [hist, setHist] = useState<string | null>(null)
  const q = useQuery({ queryKey: ['content-admin', 'campaigns'], queryFn: () => d(api.get<Campaign[]>('/api/admin/content/campaigns')) })
  const save = useMutation({ mutationFn: (c: Partial<Campaign> & { ids?: string }) => { const body = { name: c.name, description: c.description || undefined, startsAt: fromLocal(c.startsAt ?? undefined), endsAt: fromLocal(c.endsAt ?? undefined), productIds: (c.ids ?? '').split(/[\s,]+/).filter(Boolean) }; return c.id ? d(api.put(`/api/admin/content/campaigns/${c.id}`, body)) : d(api.post('/api/admin/content/campaigns', body)) }, onSuccess: () => { qc.invalidateQueries({ queryKey: ['content-admin', 'campaigns'] }); toast('success', 'Saved'); setEdit(null) } })
  return (
    <Card><div className="mb-3 flex justify-end"><Button onClick={() => setEdit({ name: '', ids: '' })}>New campaign</Button></div>
      {q.error && <Alert>{toApiError(q.error).message}</Alert>}
      <DataTable loading={q.isLoading} rows={q.data} rowKey={(r) => r.id} empty="No campaigns." columns={[{ header: 'Campaign', cell: (r) => <div><b>{r.name}</b><div className="text-xs text-slate-500">{r.description}</div></div> }, { header: 'Products', cell: (r) => r.productIds.length }, { header: 'Runs', cell: (r) => <span className="text-xs">{r.startsAt || r.endsAt ? `${when(r.startsAt)} → ${when(r.endsAt)}` : 'always'}</span> }, { header: 'Status', cell: (r) => <Badge tone={STATUS_TONE[r.status as keyof typeof STATUS_TONE]}>{r.status.toLowerCase()}</Badge> },
        { header: '', cell: (r) => <div className="flex flex-wrap gap-1"><Button variant="secondary" onClick={() => setEdit({ ...r, startsAt: toLocal(r.startsAt), endsAt: toLocal(r.endsAt), ids: r.productIds.join(', ') })} aria-label={`Edit ${r.name}`}>Edit</Button><Actions status={r.status} id={r.id} kind="campaigns" onHistory={() => setHist(r.id)} /></div> }]} />
      {edit && <Modal title={edit.id ? 'Edit campaign' : 'New campaign'} onClose={() => setEdit(null)}><form className="space-y-3" onSubmit={(e) => { e.preventDefault(); save.mutate(edit) }}>{save.error && <Alert>{toApiError(save.error).message}</Alert>}
        <TextField label="Name" value={edit.name ?? ''} onChange={(e) => setEdit({ ...edit, name: e.target.value })} maxLength={100} /><TextField label="Description" value={edit.description ?? ''} onChange={(e) => setEdit({ ...edit, description: e.target.value })} maxLength={1000} />
        <TextField label="Featured product ids (comma separated)" value={edit.ids ?? ''} onChange={(e) => setEdit({ ...edit, ids: e.target.value })} />
        <div className="grid gap-3 sm:grid-cols-2"><TextField label="Starts" type="datetime-local" value={edit.startsAt ?? ''} onChange={(e) => setEdit({ ...edit, startsAt: e.target.value })} /><TextField label="Ends" type="datetime-local" value={edit.endsAt ?? ''} onChange={(e) => setEdit({ ...edit, endsAt: e.target.value })} /></div>
        <div className="flex justify-end gap-2"><Button type="button" variant="secondary" onClick={() => setEdit(null)}>Cancel</Button><Button type="submit" loading={save.isPending} disabled={(edit.name ?? '').trim().length < 2}>Save</Button></div></form></Modal>}
      {hist && <History kind="campaigns" id={hist} onClose={() => setHist(null)} />}</Card>
  )
}

export function ContentAdminPage() {
  const [tab, setTab] = useState<Kind>('pages')
  return (
    <div className="space-y-4"><div><h1 className="text-2xl font-bold text-slate-900">Storefront content</h1><p className="text-sm text-slate-500">Pages, banners and campaigns stay in draft until you publish them. Guests only see what is published and inside its dates.</p></div>
      <div role="tablist" className="flex gap-2 border-b border-slate-200">{(['pages', 'banners', 'campaigns'] as Kind[]).map((k) => <button key={k} role="tab" aria-selected={tab === k} onClick={() => setTab(k)} className={`-mb-px border-b-2 px-3 py-2 text-sm font-medium ${tab === k ? 'border-indigo-600 text-indigo-600' : 'border-transparent text-slate-500'}`}>{k[0].toUpperCase() + k.slice(1)}</button>)}</div>
      {tab === 'pages' && <PagesTab />}{tab === 'banners' && <BannersTab />}{tab === 'campaigns' && <CampaignsTab />}
    </div>
  )
}
