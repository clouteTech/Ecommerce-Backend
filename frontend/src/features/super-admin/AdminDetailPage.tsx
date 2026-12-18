import { useState } from 'react'
import { Link, useParams } from 'react-router-dom'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { adminMgmtApi } from '../../services/adminMgmtApi'
import { toApiError } from '../../services/apiClient'
import { Alert, Badge, Button, Card, SelectField, Spinner, TextField } from '../../components/ui'
import { ConfirmDialog, Modal, useToast } from '../../components/feedback'
import { adminTone } from './AdminsPage'

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i

function ReasonDialog({ target, onClose, onSubmit, loading, error }: { target: 'ACTIVE' | 'SUSPENDED'; onClose: () => void; onSubmit: (reason: string) => void; loading: boolean; error?: string }) {
  const [reason, setReason] = useState(''); const bad = reason.trim().length < 3
  return (
    <Modal title={target === 'SUSPENDED' ? 'Suspend admin' : 'Reactivate admin'} onClose={onClose}>
      <div className="space-y-4">
        {error && <Alert>{error}</Alert>}
        <TextField label="Reason (kept in the history)" value={reason} onChange={(e) => setReason(e.target.value)} maxLength={300} />
        <div className="flex justify-end gap-2"><Button variant="secondary" onClick={onClose}>Cancel</Button>
          <Button variant={target === 'SUSPENDED' ? 'danger' : 'primary'} disabled={bad} loading={loading} onClick={() => onSubmit(reason.trim())}>{target === 'SUSPENDED' ? 'Suspend' : 'Reactivate'}</Button></div>
      </div>
    </Modal>
  )
}

export default function AdminDetailPage() {
  const { id = '' } = useParams(); const qc = useQueryClient(); const toast = useToast()
  const detail = useQuery({ queryKey: ['admin', id], queryFn: () => adminMgmtApi.detail(id) })
  const refresh = () => { qc.invalidateQueries({ queryKey: ['admin', id] }); qc.invalidateQueries({ queryKey: ['admins'] }); qc.invalidateQueries({ queryKey: ['admin-stats'] }) }
  const [name, setName] = useState<string | null>(null)
  const [reasonFor, setReasonFor] = useState<'ACTIVE' | 'SUSPENDED' | null>(null)
  const [scopeType, setScopeType] = useState('CATEGORY'); const [scopeValue, setScopeValue] = useState(''); const [revoking, setRevoking] = useState<string | null>(null)

  const rename = useMutation({ mutationFn: (v: { fullName: string; version: number }) => adminMgmtApi.rename(id, v), onSuccess: () => { refresh(); setName(null); toast('success', 'Name updated') }, onError: (e) => toast('error', toApiError(e).message) })
  const status = useMutation({ mutationFn: (v: { status: 'ACTIVE' | 'SUSPENDED'; reason: string }) => adminMgmtApi.setStatus(id, v), onSuccess: (a) => { refresh(); setReasonFor(null); toast('success', `${a.adminCode} is now ${a.status}`) } })
  const resend = useMutation({ mutationFn: () => adminMgmtApi.resend(id), onSuccess: () => toast('success', 'A new invitation was emailed; the previous link no longer works'), onError: (e) => toast('error', toApiError(e).message) })
  const assign = useMutation({ mutationFn: () => adminMgmtApi.assign(id, { scopeType, scopeValue: scopeValue.trim() }), onSuccess: () => { refresh(); setScopeValue(''); toast('success', 'Scope assigned') }, onError: (e) => toast('error', toApiError(e).message) })
  const revoke = useMutation({ mutationFn: (aid: string) => adminMgmtApi.revoke(id, aid), onSuccess: () => { refresh(); setRevoking(null); toast('success', 'Scope revoked') }, onError: (e) => { setRevoking(null); toast('error', toApiError(e).message) } })

  if (detail.isLoading) return <Spinner />
  if (detail.error || !detail.data) return <Alert>{detail.error ? toApiError(detail.error).message : 'Not found'}</Alert>
  const { profile: p, assignments, statusHistory, invitations, email, username } = detail.data
  const locked = p.adminCode.startsWith('SUPER')
  const active = assignments.filter((a) => !a.revokedAt)

  return (
    <div className="space-y-5">
      <div><Link to="/super-admin/admins" className="text-sm text-indigo-600 hover:underline">← All admins</Link>
        <h1 className="mt-1 text-2xl font-bold text-slate-900">{p.fullName} <span className="font-mono text-base text-slate-400">{p.adminCode}</span></h1></div>
      <div className="grid gap-4 md:grid-cols-2">
        <Card title="Profile">
          <dl className="space-y-2 text-sm">
            <div className="flex justify-between"><dt className="text-slate-500">Status</dt><dd><Badge tone={adminTone(p.status)}>{p.status}</Badge></dd></div>
            <div className="flex justify-between"><dt className="text-slate-500">Username</dt><dd>{username ?? '-'}</dd></div>
            <div className="flex justify-between"><dt className="text-slate-500">Email</dt><dd>{email ?? '-'}</dd></div>
            <div className="flex justify-between"><dt className="text-slate-500">Created</dt><dd>{new Date(p.createdAt).toLocaleString()}</dd></div>
          </dl>
          {!locked && (name === null ? (
            <div className="mt-4 flex flex-wrap gap-2">
              <Button variant="secondary" onClick={() => setName(p.fullName)}>Edit name</Button>
              {p.status === 'ACTIVE' && <Button variant="danger" onClick={() => setReasonFor('SUSPENDED')}>Suspend</Button>}
              {p.status === 'SUSPENDED' && <Button onClick={() => setReasonFor('ACTIVE')}>Reactivate</Button>}
              {p.status === 'INVITED' && <Button loading={resend.isPending} onClick={() => resend.mutate()}>Resend invitation</Button>}
            </div>
          ) : (
            <div className="mt-4 space-y-2">
              <TextField label="Full name" value={name} onChange={(e) => setName(e.target.value)} />
              <div className="flex gap-2"><Button disabled={name.trim().length < 2} loading={rename.isPending} onClick={() => rename.mutate({ fullName: name, version: p.version })}>Save</Button><Button variant="secondary" onClick={() => setName(null)}>Cancel</Button></div>
            </div>
          ))}
          {locked && <p className="mt-3 text-xs text-slate-500">The Super Admin profile is protected and cannot be edited or suspended here.</p>}
        </Card>
        <Card title="Invitations">
          {invitations.length === 0 ? <p className="text-sm text-slate-500">No invitations.</p> : (
            <ul className="space-y-2 text-sm">{invitations.map((i) => (
              <li key={i.id} className="flex items-center justify-between"><span>{new Date(i.createdAt).toLocaleString()}</span><Badge tone={i.status === 'ACCEPTED' ? 'green' : i.status === 'PENDING' ? 'amber' : 'slate'}>{i.status}</Badge></li>))}</ul>)}
        </Card>
      </div>

      <Card title="Scope of responsibility">
        {active.length === 0 ? <p className="text-sm text-slate-500">No scope assigned: this admin works across everything their role allows.</p> : (
          <ul className="divide-y text-sm">{active.map((a) => (
            <li key={a.id} className="flex items-center justify-between py-2"><span><Badge tone="indigo">{a.scopeType}</Badge> <span className="ml-2 font-mono text-xs">{a.scopeValue}</span></span>
              <Button variant="secondary" onClick={() => setRevoking(a.id)}>Revoke</Button></li>))}</ul>)}
        {!locked && (
          <form className="mt-4 grid gap-3 sm:grid-cols-[10rem_1fr_auto] sm:items-end" onSubmit={(e) => { e.preventDefault(); assign.mutate() }}>
            <SelectField label="Scope type" value={scopeType} onChange={(e) => setScopeType(e.target.value)}><option>CATEGORY</option><option>SELLER</option><option>REGION</option></SelectField>
            <TextField label="Scope id (UUID)" value={scopeValue} onChange={(e) => setScopeValue(e.target.value)} error={scopeValue && !UUID.test(scopeValue.trim()) ? 'Enter a valid UUID' : undefined} />
            <Button type="submit" disabled={!UUID.test(scopeValue.trim())} loading={assign.isPending}>Assign</Button>
          </form>)}
      </Card>

      <Card title="Activity timeline">
        <ol className="space-y-3 text-sm">{statusHistory.map((h) => (
          <li key={h.id} className="border-l-2 border-indigo-200 pl-3">
            <div className="font-medium">{h.fromStatus ? `${h.fromStatus} → ${h.toStatus}` : h.toStatus}</div>
            <div className="text-slate-600">{h.reason}</div><div className="text-xs text-slate-400">{new Date(h.createdAt).toLocaleString()}</div>
          </li>))}</ol>
      </Card>

      {reasonFor && <ReasonDialog target={reasonFor} onClose={() => setReasonFor(null)} loading={status.isPending} error={status.error ? toApiError(status.error).message : undefined} onSubmit={(reason) => status.mutate({ status: reasonFor, reason })} />}
      {revoking && <ConfirmDialog danger title="Revoke scope" message="Remove this scope from the admin?" confirmLabel="Revoke" loading={revoke.isPending} onConfirm={() => revoke.mutate(revoking)} onCancel={() => setRevoking(null)} />}
    </div>
  )
}