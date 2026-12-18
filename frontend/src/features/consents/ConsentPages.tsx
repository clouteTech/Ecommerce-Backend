import { useEffect, useState } from 'react'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { api, toApiError } from '../../services/apiClient'
import { Alert, Badge, Button, Card, SelectField, Spinner, TextField } from '../../components/ui'
import { Modal, useToast } from '../../components/feedback'
import { DataTable } from '../../components/Table'

const d = <T,>(p: Promise<{ data: T }>) => p.then((r) => r.data)
const when = (v?: string | null) => (v ? new Date(v).toLocaleString() : '-')
export interface Consent { consentType: string; title: string; content: string; mandatory: boolean; currentVersion: string; acceptedVersion?: string | null; status: string; accepted: boolean; actionRequired: boolean; grantedAt?: string | null; withdrawnAt?: string | null }
interface Entry { id: string; consentType: string; version: string; action: string; source: string; createdAt: string }

export const consentApi = {
  mine: () => d(api.get<Consent[]>('/api/customer/consents')),
  change: (type: string, version: string, granted: boolean, source: 'PROFILE' | 'CHECKOUT' | 'REGISTRATION') => d(api.put<Consent>(`/api/customer/consents/${type}`, { version, granted, source })),
  history: () => d(api.get<Entry[]>('/api/customer/consents/history')),
}

/** Customer: read each document, give or withdraw consent, see the history. */
export function ConsentsPage() {
  const qc = useQueryClient(); const toast = useToast(); const [read, setRead] = useState<Consent | null>(null)
  const q = useQuery({ queryKey: ['consents'], queryFn: consentApi.mine }); const hist = useQuery({ queryKey: ['consent-history'], queryFn: consentApi.history })
  const m = useMutation({ mutationFn: (v: { c: Consent; granted: boolean }) => consentApi.change(v.c.consentType, v.c.currentVersion, v.granted, 'PROFILE'), onSuccess: (_r, v) => { toast('success', v.granted ? 'Thank you, saved' : 'Your choice is saved'); qc.invalidateQueries({ queryKey: ['consents'] }); qc.invalidateQueries({ queryKey: ['consent-history'] }) }, onError: (e) => toast('error', toApiError(e).message) })
  return (
    <div className="space-y-5"><div><h1 className="text-2xl font-bold text-slate-900">Privacy and consents</h1><p className="text-sm text-slate-500">What you have agreed to, and what you can change. Every change is recorded with its date.</p></div>
      {q.error && <Alert>{toApiError(q.error).message}</Alert>}
      {q.isLoading ? <Spinner /> : <div className="space-y-3">{q.data?.map((c) => (
        <Card key={c.consentType}><div className="flex flex-wrap items-center justify-between gap-3">
          <div><p className="font-semibold">{c.title} <span className="text-xs font-normal text-slate-500">version {c.currentVersion}</span></p>
            <p className="text-xs text-slate-500">{c.accepted && !c.actionRequired ? `Accepted ${when(c.grantedAt)}` : c.status === 'WITHDRAWN' ? `Withdrawn ${when(c.withdrawnAt)}` : c.actionRequired ? 'Please read and accept the current version' : 'Not given'}{c.mandatory ? ' · required to use your account' : ' · optional'}</p></div>
          <div className="flex items-center gap-2">{c.accepted && !c.actionRequired ? <Badge tone="green">accepted</Badge> : <Badge tone={c.actionRequired ? 'amber' : 'slate'}>{c.actionRequired ? 'action needed' : 'off'}</Badge>}
            <Button variant="secondary" onClick={() => setRead(c)}>Read</Button>
            {c.mandatory ? (c.actionRequired && <Button loading={m.isPending} onClick={() => m.mutate({ c, granted: true })}>Accept</Button>) : <Button variant={c.accepted ? 'secondary' : 'primary'} loading={m.isPending} onClick={() => m.mutate({ c, granted: !c.accepted })}>{c.accepted ? 'Withdraw' : 'Agree'}</Button>}</div></div></Card>))}</div>}
      <Card title="Your history"><DataTable rows={hist.data} loading={hist.isLoading} rowKey={(r) => r.id} empty="Nothing recorded yet." columns={[{ header: 'When', cell: (r) => when(r.createdAt) }, { header: 'Document', cell: (r) => r.consentType.toLowerCase() }, { header: 'Version', cell: (r) => r.version }, { header: 'Action', cell: (r) => <Badge tone={r.action === 'GRANTED' ? 'green' : 'amber'}>{r.action.toLowerCase()}</Badge> }, { header: 'Where', cell: (r) => r.source.toLowerCase() }]} /></Card>
      {read && <Modal title={`${read.title} (version ${read.currentVersion})`} onClose={() => setRead(null)}><p className="whitespace-pre-wrap text-sm text-slate-700">{read.content}</p><div className="mt-4 flex justify-end"><Button variant="secondary" onClick={() => setRead(null)}>Close</Button></div></Modal>}
    </div>
  )
}

/** Shown on the checkout page while the latest terms or privacy policy have not been accepted. Accepting records the consent, then lets the caller continue. */
export function ConsentGate({ onReady }: { onReady: (ready: boolean) => void }) {
  const qc = useQueryClient(); const toast = useToast(); const [agree, setAgree] = useState(false)
  const q = useQuery({ queryKey: ['consents'], queryFn: consentApi.mine })
  const need = (q.data ?? []).filter((c) => c.mandatory && c.actionRequired)
  const m = useMutation({ mutationFn: async () => { for (const c of need) await consentApi.change(c.consentType, c.currentVersion, true, 'CHECKOUT') }, onSuccess: () => { qc.invalidateQueries({ queryKey: ['consents'] }); toast('success', 'Thank you, saved'); onReady(true) }, onError: (e) => toast('error', toApiError(e).message) })
  const ready = !q.isLoading && need.length === 0
  useEffect(() => { onReady(ready) }, [ready, onReady])
  if (q.isLoading || need.length === 0) return null
  return (
    <Card title="Before you order"><label className="flex items-start gap-2 text-sm"><input type="checkbox" className="mt-1" checked={agree} onChange={(e) => setAgree(e.target.checked)} /><span>I have read and accept the {need.map((c, i) => <span key={c.consentType}>{i > 0 ? ' and ' : ''}<b>{c.title.toLowerCase()}</b> (version {c.currentVersion})</span>)}.</span></label>
      <details className="mt-2 text-xs text-slate-600"><summary className="cursor-pointer">Read the text</summary>{need.map((c) => <p key={c.consentType} className="mt-2 whitespace-pre-wrap"><b>{c.title}</b>: {c.content}</p>)}</details>
      <Button className="mt-3" disabled={!agree} loading={m.isPending} onClick={() => m.mutate()}>Accept and continue</Button></Card>
  )
}

// ---------------- admin ----------------
interface Doc { id: string; consentType: string; version: string; title: string; content: string; mandatory: boolean; status: string; publishedBy: string; publishedAt: string }
export function ConsentAdminPage() {
  const qc = useQueryClient(); const toast = useToast(); const [open, setOpen] = useState(false); const [f, setF] = useState({ consentType: 'TERMS', version: '', title: '', content: '' })
  const docs = useQuery({ queryKey: ['consent-docs'], queryFn: () => d(api.get<Doc[]>('/api/admin/consents/documents')) })
  const stats = useQuery({ queryKey: ['consent-stats'], queryFn: () => d(api.get<{ customers: number; byType: { consentType: string; granted: number; withdrawn: number }[] }>('/api/admin/consents/stats')) })
  const pub = useMutation({ mutationFn: () => d(api.post('/api/admin/consents/documents', { ...f, version: f.version.trim(), title: f.title.trim(), content: f.content.trim() })), onSuccess: () => { toast('success', 'Published. Customers must accept a new mandatory version again.'); setOpen(false); qc.invalidateQueries({ queryKey: ['consent-docs'] }) } })
  const ok = /^[0-9A-Za-z._-]{1,20}$/.test(f.version.trim()) && f.title.trim().length >= 3 && f.content.trim().length >= 20
  return (
    <div className="space-y-5"><div className="flex flex-wrap items-center justify-between gap-3"><div><h1 className="text-2xl font-bold text-slate-900">Consent documents</h1><p className="text-sm text-slate-500">Terms, privacy policy and marketing text, with versions. Publishing a new version retires the old one.</p></div><Button onClick={() => setOpen(true)}>Publish new version</Button></div>
      {stats.data && <div className="grid gap-3 sm:grid-cols-4">{stats.data.byType.map((b) => <Card key={b.consentType}><p className="text-2xl font-bold">{b.granted}</p><p className="text-xs text-slate-500">{b.consentType.toLowerCase()} given · {b.withdrawn} withdrawn</p></Card>)}<Card><p className="text-2xl font-bold">{stats.data.customers}</p><p className="text-xs text-slate-500">customers</p></Card></div>}
      {docs.error && <Alert>{toApiError(docs.error).message}</Alert>}
      <Card><DataTable loading={docs.isLoading} rows={docs.data} rowKey={(r) => r.id} empty="No documents." columns={[{ header: 'Document', cell: (r) => <div><b>{r.title}</b><div className="text-xs text-slate-500">{r.consentType.toLowerCase()} · version {r.version}</div></div> }, { header: 'Required', cell: (r) => r.mandatory ? 'yes' : 'no' }, { header: 'Status', cell: (r) => <Badge tone={r.status === 'ACTIVE' ? 'green' : 'slate'}>{r.status.toLowerCase()}</Badge> }, { header: 'Published', cell: (r) => <span className="text-xs">{when(r.publishedAt)}</span> }]} /></Card>
      {open && <Modal title="Publish a new version" onClose={() => setOpen(false)} wide><form className="space-y-3" onSubmit={(e) => { e.preventDefault(); pub.mutate() }}>{pub.error && <Alert>{toApiError(pub.error).message}</Alert>}
        <div className="grid gap-3 sm:grid-cols-2"><SelectField label="Document" value={f.consentType} onChange={(e) => setF({ ...f, consentType: e.target.value })}><option value="TERMS">Terms and conditions</option><option value="PRIVACY">Privacy policy</option><option value="MARKETING">Marketing</option></SelectField><TextField label="Version" value={f.version} onChange={(e) => setF({ ...f, version: e.target.value })} hint="e.g. 2.0" /></div>
        <TextField label="Title" value={f.title} onChange={(e) => setF({ ...f, title: e.target.value })} maxLength={120} />
        <label className="block text-sm font-medium text-slate-700">Text<textarea className="mt-1 w-full rounded-lg border border-slate-300 px-3 py-2 text-sm" rows={8} maxLength={4000} value={f.content} onChange={(e) => setF({ ...f, content: e.target.value })} /></label>
        <Alert kind="info">Customers who accepted an earlier version of a required document will be asked to accept this one before their next order.</Alert>
        <div className="flex justify-end gap-2"><Button type="button" variant="secondary" onClick={() => setOpen(false)}>Cancel</Button><Button type="submit" loading={pub.isPending} disabled={!ok}>Publish</Button></div></form></Modal>}
    </div>
  )
}
