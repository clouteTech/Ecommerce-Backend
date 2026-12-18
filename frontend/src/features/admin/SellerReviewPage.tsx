import { useState } from 'react'
import { Link, useLocation, useParams } from 'react-router-dom'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { openDocument, sellerApi } from '../../services/sellerApi'
import { toApiError } from '../../services/apiClient'
import { Alert, Badge, Button, Card, Spinner, TextField } from '../../components/ui'
import { Modal, useToast } from '../../components/feedback'
import { sellerTone } from '../seller/KycPage'
import { portalBase } from './SellersPage'

type Action = 'APPROVED' | 'REJECTED' | 'RESUBMIT' | 'SUSPEND' | 'REACTIVATE'
const TITLE: Record<Action, string> = { APPROVED: 'Approve seller', REJECTED: 'Reject seller', RESUBMIT: 'Request changes', SUSPEND: 'Suspend seller', REACTIVATE: 'Reactivate seller' }

export default function SellerReviewPage() {
  const { id = '' } = useParams(); const { pathname } = useLocation(); const qc = useQueryClient(); const toast = useToast()
  const q = useQuery({ queryKey: ['seller', id], queryFn: () => sellerApi.detail(id) })
  const [action, setAction] = useState<Action | null>(null); const [remarks, setRemarks] = useState(''); const [rejected, setRejected] = useState<Set<string>>(new Set())
  const close = () => { setAction(null); setRemarks(''); setRejected(new Set()) }
  const run = useMutation({
    mutationFn: () => {
      if (action === 'SUSPEND' || action === 'REACTIVATE') return sellerApi.setActive(id, { active: action === 'REACTIVATE', reason: remarks.trim() })
      return sellerApi.decide(id, { decision: action as 'APPROVED' | 'REJECTED' | 'RESUBMIT', remarks: remarks.trim() || undefined, rejectedDocumentIds: action === 'RESUBMIT' ? [...rejected] : undefined })
    },
    onSuccess: (p) => { qc.invalidateQueries({ queryKey: ['seller', id] }); qc.invalidateQueries({ queryKey: ['sellers'] }); qc.invalidateQueries({ queryKey: ['seller-stats'] }); toast('success', `${p.sellerCode} is now ${p.status}`); close() },
  })
  if (q.isLoading) return <Spinner />
  if (q.error || !q.data) return <Alert>{q.error ? toApiError(q.error).message : 'Not found'}</Alert>
  const { kyc, email, username } = q.data; const p = kyc.profile
  const needsRemarks = action !== 'APPROVED'
  const invalid = (needsRemarks && remarks.trim().length < 3) || (action === 'RESUBMIT' && rejected.size === 0)
  const toggle = (docId: string) => setRejected((s) => { const n = new Set(s); n.has(docId) ? n.delete(docId) : n.add(docId); return n })
  return (
    <div className="space-y-5">
      <div><Link to={`${portalBase(pathname)}/sellers`} className="text-sm text-indigo-600 hover:underline">← All sellers</Link>
        <div className="mt-1 flex flex-wrap items-center justify-between gap-2">
          <h1 className="text-2xl font-bold text-slate-900">{p.businessName} <span className="font-mono text-base text-slate-400">{p.sellerCode}</span></h1>
          <Badge tone={sellerTone(p.status)}>{p.status}</Badge></div></div>
      <div className="grid gap-4 md:grid-cols-2">
        <Card title="Seller">
          <dl className="space-y-2 text-sm">
            <div className="flex justify-between"><dt className="text-slate-500">Username</dt><dd>{username ?? '-'}</dd></div>
            <div className="flex justify-between"><dt className="text-slate-500">Email</dt><dd>{email ?? '-'}</dd></div>
            <div className="flex justify-between"><dt className="text-slate-500">Registered</dt><dd>{new Date(p.createdAt).toLocaleDateString()}</dd></div>
          </dl>
        </Card>
        <Card title="Bank account">
          {kyc.bankAccount ? (
            <dl className="space-y-2 text-sm">
              <div className="flex justify-between"><dt className="text-slate-500">Holder</dt><dd>{kyc.bankAccount.accountHolder}</dd></div>
              <div className="flex justify-between"><dt className="text-slate-500">Bank</dt><dd>{kyc.bankAccount.bankName} · {kyc.bankAccount.ifsc}</dd></div>
              <div className="flex justify-between"><dt className="text-slate-500">Account</dt><dd className="font-mono">{kyc.bankAccount.accountMasked}</dd></div>
            </dl>) : <p className="text-sm text-slate-500">No bank account on file.</p>}
        </Card>
      </div>
      <Card title="KYC documents">
        <ul className="divide-y">{kyc.documents.map((d) => (
          <li key={d.id} className="flex flex-wrap items-center justify-between gap-2 py-3">
            <div><div className="font-medium">{d.documentType.replace('_', ' ')}</div><div className="text-xs text-slate-500">{d.originalName} · <Badge tone={sellerTone(d.status)}>{d.status}</Badge></div></div>
            <Button variant="secondary" onClick={() => openDocument(`/api/admin/sellers/${id}/documents/${d.id}/file`).catch((e) => toast('error', toApiError(e).message))}>Open document</Button>
          </li>))}</ul>
        {kyc.documents.length === 0 && <p className="text-sm text-slate-500">No documents uploaded.</p>}
      </Card>
      <div className="flex flex-wrap gap-2">
        {p.status === 'UNDER_REVIEW' && (<>
          <Button onClick={() => setAction('APPROVED')}>Approve</Button>
          <Button variant="secondary" onClick={() => setAction('RESUBMIT')}>Request changes</Button>
          <Button variant="danger" onClick={() => setAction('REJECTED')}>Reject</Button></>)}
        {p.status === 'APPROVED' && <Button variant="danger" onClick={() => setAction('SUSPEND')}>Suspend seller</Button>}
        {p.status === 'SUSPENDED' && <Button onClick={() => setAction('REACTIVATE')}>Reactivate seller</Button>}
      </div>
      <Card title="History">
        <ol className="space-y-2 text-sm">{kyc.history.map((h) => (
          <li key={h.id} className="border-l-2 border-indigo-200 pl-3"><div className="font-medium">{h.fromStatus ? `${h.fromStatus} → ${h.toStatus}` : h.toStatus}</div><div className="text-slate-600">{h.reason}</div><div className="text-xs text-slate-400">{new Date(h.createdAt).toLocaleString()}</div></li>))}</ol>
      </Card>
      {action && (
        <Modal title={TITLE[action]} onClose={close}>
          <div className="space-y-4">
            {run.error && <Alert>{toApiError(run.error).message}</Alert>}
            {action === 'RESUBMIT' && (
              <fieldset className="space-y-1"><legend className="text-sm font-medium text-slate-700">Documents the seller must replace</legend>
                {kyc.documents.map((d) => (<label key={d.id} className="flex items-center gap-2 text-sm"><input type="checkbox" checked={rejected.has(d.id)} onChange={() => toggle(d.id)} />{d.documentType.replace('_', ' ')}</label>))}
              </fieldset>)}
            <TextField label={needsRemarks ? 'Reason / remarks (shown to the seller)' : 'Remarks (optional)'} value={remarks} onChange={(e) => setRemarks(e.target.value)} maxLength={300} />
            <div className="flex justify-end gap-2"><Button variant="secondary" onClick={close}>Cancel</Button>
              <Button variant={action === 'REJECTED' || action === 'SUSPEND' ? 'danger' : 'primary'} disabled={invalid} loading={run.isPending} onClick={() => run.mutate()}>{TITLE[action]}</Button></div>
          </div>
        </Modal>)}
    </div>
  )
}
