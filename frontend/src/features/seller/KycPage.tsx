import { useRef } from 'react'
import { useForm } from 'react-hook-form'
import { zodResolver } from '@hookform/resolvers/zod'
import { z } from 'zod'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { isAxiosError } from 'axios'
import { openDocument, sellerApi } from '../../services/sellerApi'
import { toApiError } from '../../services/apiClient'
import { Alert, Badge, Button, Card, Spinner, TextField } from '../../components/ui'
import { useToast } from '../../components/feedback'
import type { DocType, KycView, SellerStatus } from '../../types/sellers'

export const sellerTone = (s: string) => (s === 'APPROVED' || s === 'VERIFIED' ? 'green' : s === 'REJECTED' || s === 'SUSPENDED' ? 'red' : s === 'UNDER_REVIEW' || s === 'PENDING' ? 'amber' : s === 'RESUBMIT_REQUIRED' ? 'amber' : 'slate') as 'green' | 'red' | 'amber' | 'slate'
const DOCS: { type: DocType; label: string }[] = [{ type: 'PAN', label: 'PAN card' }, { type: 'GST', label: 'GST certificate' }, { type: 'ADDRESS_PROOF', label: 'Business address proof' }]
const nameSchema = z.object({ businessName: z.string().trim().min(2, 'Enter your business name').max(150) })
const bankSchema = z.object({
  accountHolder: z.string().trim().min(2, 'Enter the account holder name').max(120),
  bankName: z.string().trim().min(2, 'Enter the bank name').max(100),
  ifsc: z.string().trim().regex(/^[A-Za-z]{4}0[A-Za-z0-9]{6}$/, 'Invalid IFSC (e.g. HDFC0001234)'),
  accountNumber: z.string().trim().regex(/^[0-9]{9,18}$/, '9 to 18 digits'),
})
const MAX = 5 * 1024 * 1024

function CreateProfile() {
  const qc = useQueryClient(); const toast = useToast()
  const { register, handleSubmit, formState: { errors } } = useForm<z.infer<typeof nameSchema>>({ resolver: zodResolver(nameSchema) })
  const m = useMutation({ mutationFn: (v: z.infer<typeof nameSchema>) => sellerApi.createProfile(v.businessName), onSuccess: () => { qc.invalidateQueries({ queryKey: ['seller-kyc'] }); toast('success', 'Seller profile created') } })
  return (
    <Card title="Create your seller profile">
      <form onSubmit={handleSubmit((v) => m.mutate(v))} className="max-w-md space-y-4" noValidate>
        <p className="text-sm text-slate-600">Tell us the name of your business, then upload your KYC documents and bank details for review.</p>
        {m.error && <Alert>{toApiError(m.error).message}</Alert>}
        <TextField label="Business name" error={errors.businessName?.message} {...register('businessName')} />
        <Button type="submit" loading={m.isPending}>Create profile</Button>
      </form>
    </Card>
  )
}

function DocRow({ type, label, view, editable }: { type: DocType; label: string; view: KycView; editable: boolean }) {
  const qc = useQueryClient(); const toast = useToast(); const input = useRef<HTMLInputElement>(null)
  const doc = view.documents.find((d) => d.documentType === type)
  const up = useMutation({
    mutationFn: (f: File) => sellerApi.upload(type, f),
    onSuccess: () => { qc.invalidateQueries({ queryKey: ['seller-kyc'] }); toast('success', `${label} uploaded`) },
    onError: (e) => toast('error', toApiError(e).message),
  })
  const pick = (f?: File) => {
    if (!f) return
    if (f.size > MAX) { toast('error', 'Files can be at most 5 MB'); return }
    if (!/\.(pdf|png|jpe?g)$/i.test(f.name)) { toast('error', 'Only PDF, PNG or JPEG files are accepted'); return }
    up.mutate(f)
  }
  return (
    <li className="flex flex-wrap items-center justify-between gap-2 py-3">
      <div>
        <div className="font-medium">{label}</div>
        {doc ? <div className="text-xs text-slate-500">{doc.originalName} · <Badge tone={sellerTone(doc.status)}>{doc.status}</Badge></div> : <div className="text-xs text-slate-500">Not uploaded</div>}
      </div>
      <div className="flex gap-2">
        {doc && <Button variant="secondary" onClick={() => openDocument(`/api/seller/kyc/documents/${doc.id}/file`).catch((e) => toast('error', toApiError(e).message))}>View</Button>}
        {editable && (<>
          <input ref={input} type="file" accept=".pdf,.png,.jpg,.jpeg,application/pdf,image/png,image/jpeg" className="sr-only" aria-label={`${label} file`} onChange={(e) => { pick(e.target.files?.[0]); e.target.value = '' }} />
          <Button variant="secondary" loading={up.isPending} onClick={() => input.current?.click()}>{doc ? 'Replace' : 'Upload'}</Button>
        </>)}
      </div>
    </li>
  )
}

function BankForm({ view, editable }: { view: KycView; editable: boolean }) {
  const qc = useQueryClient(); const toast = useToast()
  const { register, handleSubmit, formState: { errors } } = useForm<z.infer<typeof bankSchema>>({ resolver: zodResolver(bankSchema), defaultValues: { accountHolder: view.bankAccount?.accountHolder ?? view.profile.businessName, bankName: view.bankAccount?.bankName ?? '', ifsc: view.bankAccount?.ifsc ?? '' } })
  const m = useMutation({ mutationFn: sellerApi.saveBank, onSuccess: () => { qc.invalidateQueries({ queryKey: ['seller-kyc'] }); toast('success', 'Bank account saved') } })
  return (
    <Card title="Bank account for payouts">
      {view.bankAccount && <p className="mb-3 text-sm text-slate-600">Current account: <span className="font-mono">{view.bankAccount.accountMasked}</span> · {view.bankAccount.bankName} · {view.bankAccount.ifsc}</p>}
      {!editable ? <p className="text-sm text-slate-500">Bank details cannot be changed while your account is {view.profile.status.replace('_', ' ').toLowerCase()}.</p> : (
        <form onSubmit={handleSubmit((v) => m.mutate(v))} className="grid gap-3 sm:grid-cols-2" noValidate>
          {m.error && <div className="sm:col-span-2"><Alert>{toApiError(m.error).message}</Alert></div>}
          <TextField label="Account holder" error={errors.accountHolder?.message} {...register('accountHolder')} />
          <TextField label="Bank name" error={errors.bankName?.message} {...register('bankName')} />
          <TextField label="IFSC" error={errors.ifsc?.message} {...register('ifsc')} />
          <TextField label="Account number" inputMode="numeric" autoComplete="off" error={errors.accountNumber?.message} hint="Stored encrypted; only the last 4 digits are ever shown." {...register('accountNumber')} />
          <div className="sm:col-span-2"><Button type="submit" loading={m.isPending}>{view.bankAccount ? 'Replace bank account' : 'Save bank account'}</Button></div>
        </form>)}
    </Card>
  )
}

export default function KycPage() {
  const qc = useQueryClient(); const toast = useToast()
  const q = useQuery({ queryKey: ['seller-kyc'], queryFn: sellerApi.profile, retry: false })
  const submit = useMutation({ mutationFn: sellerApi.submit, onSuccess: () => { qc.invalidateQueries({ queryKey: ['seller-kyc'] }); toast('success', 'Submitted for review') }, onError: (e) => toast('error', toApiError(e).message) })
  if (q.isLoading) return <Spinner />
  if (q.error && isAxiosError(q.error) && q.error.response?.status === 404) return <div className="space-y-4"><h1 className="text-2xl font-bold text-slate-900">Seller profile and KYC</h1><CreateProfile /></div>
  if (q.error || !q.data) return <Alert>{toApiError(q.error).message}</Alert>
  const v = q.data; const st = v.profile.status as SellerStatus
  const editable = st === 'DRAFT' || st === 'RESUBMIT_REQUIRED'
  const lastReason = v.history.find((h) => h.toStatus === st)?.reason
  return (
    <div className="space-y-5">
      <div className="flex flex-wrap items-center justify-between gap-2">
        <div><h1 className="text-2xl font-bold text-slate-900">{v.profile.businessName} <span className="font-mono text-base text-slate-400">{v.profile.sellerCode}</span></h1>
          <p className="text-sm text-slate-500">Seller profile and KYC verification</p></div>
        <Badge tone={sellerTone(st)}>{st.replace('_', ' ')}</Badge>
      </div>
      {st === 'UNDER_REVIEW' && <Alert kind="info">Your documents are being reviewed. You will be able to sell once an administrator approves them.</Alert>}
      {st === 'APPROVED' && <Alert kind="success">Your seller account is approved.</Alert>}
      {st === 'RESUBMIT_REQUIRED' && <Alert>An administrator asked for changes: {lastReason}. Replace the rejected document(s) and submit again.</Alert>}
      {(st === 'REJECTED' || st === 'SUSPENDED') && <Alert>Your seller account is {st.toLowerCase()}: {lastReason}</Alert>}
      <Card title="KYC documents">
        <ul className="divide-y">{DOCS.map((d) => <DocRow key={d.type} {...d} view={v} editable={editable} />)}</ul>
        <p className="mt-2 text-xs text-slate-500">PDF, PNG or JPEG, up to 5 MB each. Files are stored in private storage and only you and reviewing administrators can open them.</p>
      </Card>
      <BankForm key={v.bankAccount?.id ?? 'none'} view={v} editable={editable} />
      {editable && (
        <Card title="Submit for review">
          {v.missing.length > 0 ? <p className="text-sm text-slate-600">Still needed: {v.missing.join(', ')}.</p> : <p className="text-sm text-slate-600">Everything is in place.</p>}
          <div className="mt-3"><Button disabled={v.missing.length > 0} loading={submit.isPending} onClick={() => submit.mutate()}>Submit for review</Button></div>
        </Card>)}
      <Card title="History">
        <ol className="space-y-2 text-sm">{v.history.map((h) => (
          <li key={h.id} className="border-l-2 border-indigo-200 pl-3"><div className="font-medium">{h.fromStatus ? `${h.fromStatus} → ${h.toStatus}` : h.toStatus}</div><div className="text-slate-600">{h.reason}</div><div className="text-xs text-slate-400">{new Date(h.createdAt).toLocaleString()}</div></li>))}</ol>
      </Card>
    </div>
  )
}
