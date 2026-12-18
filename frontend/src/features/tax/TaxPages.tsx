import { useState } from 'react'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { api, toApiError } from '../../services/apiClient'
import { Alert, Badge, Button, Card, SelectField, TextField } from '../../components/ui'
import { Modal, useToast } from '../../components/feedback'
import { DataTable } from '../../components/Table'

const d = <T,>(p: Promise<{ data: T }>) => p.then((r) => r.data)
interface Rate { id: string; country: string; state?: string | null; taxClass: string; ratePercent: number; validFrom: string; validTo?: string | null; status: string; createdBy: string }
interface Quote { parts: { taxClass: string; ratePercent: number; taxableIncludingTax: number; tax: number }[]; totalTax: number }
const inr = (n: number) => new Intl.NumberFormat('en-IN', { style: 'currency', currency: 'INR' }).format(n)

export function TaxAdminPage() {
  const qc = useQueryClient(); const toast = useToast(); const [cls, setCls] = useState(''); const [status, setStatus] = useState('ACTIVE'); const [add, setAdd] = useState(false); const [hist, setHist] = useState<Rate | null>(null); const [end, setEnd] = useState<Rate | null>(null)
  const q = useQuery({ queryKey: ['tax-rates', cls, status], queryFn: () => d(api.get<Rate[]>('/api/admin/pricing/tax-rates', { params: { taxClass: cls || undefined, status: status || undefined } })) })
  const upd = useMutation({ mutationFn: (v: { id: string; status?: string; validTo?: string; reason: string }) => d(api.put(`/api/admin/pricing/tax-rates/${v.id}`, { status: v.status, validTo: v.validTo, reason: v.reason })), onSuccess: () => { qc.invalidateQueries({ queryKey: ['tax-rates'] }); toast('success', 'Saved'); setEnd(null) }, onError: (e) => toast('error', toApiError(e).message) })
  return (
    <div className="space-y-5">
      <div className="flex flex-wrap items-center justify-between gap-3"><div><h1 className="text-2xl font-bold text-slate-900">Tax rates</h1><p className="text-sm text-slate-500">Prices include tax. The rate for an order line comes from its product's tax class and the delivery state; a state rate beats the country rate. Rates are never edited: end one and add the next, so past orders stay explainable.</p></div><Button onClick={() => setAdd(true)}>Add rate</Button></div>
      <QuoteBox />
      <Card>
        <div className="mb-3 grid gap-3 sm:grid-cols-3"><TextField label="Tax class" value={cls} onChange={(e) => setCls(e.target.value.toUpperCase())} placeholder="STANDARD" /><SelectField label="Status" value={status} onChange={(e) => setStatus(e.target.value)}><option value="">All</option><option>ACTIVE</option><option>INACTIVE</option></SelectField></div>
        {q.error && <Alert>{toApiError(q.error).message}</Alert>}
        <DataTable loading={q.isLoading} rows={q.data} rowKey={(r) => r.id} empty="No rates match." columns={[{ header: 'Class', cell: (r) => <b>{r.taxClass}</b> }, { header: 'Where', cell: (r) => r.state ? `${r.state}, ${r.country}` : `All of ${r.country}` }, { header: 'Rate', cell: (r) => `${Number(r.ratePercent).toFixed(2)}%` }, { header: 'Valid', cell: (r) => `${r.validFrom} → ${r.validTo ?? 'open'}` },
          { header: 'Status', cell: (r) => <Badge tone={r.status === 'ACTIVE' ? 'green' : 'slate'}>{r.status.toLowerCase()}</Badge> }, { header: '', cell: (r) => <div className="flex gap-1"><Button variant="secondary" onClick={() => setEnd(r)}>End or switch off</Button><Button variant="secondary" onClick={() => setHist(r)}>History</Button></div> }]} />
      </Card>
      {add && <AddRate onClose={() => setAdd(false)} />}
      {hist && <RateHistory rate={hist} onClose={() => setHist(null)} />}
      {end && <EndRate rate={end} busy={upd.isPending} onClose={() => setEnd(null)} onSave={(v) => upd.mutate({ id: end.id, ...v })} />}
    </div>
  )
}

function QuoteBox() {
  const [state, setState] = useState('Karnataka'); const [amount, setAmount] = useState('1118'); const [klass, setKlass] = useState('STANDARD')
  const m = useMutation({ mutationFn: () => d(api.post<Quote>('/api/admin/pricing/tax-quote', { country: 'IN', state: state.trim(), lines: [{ taxClass: klass.trim().toUpperCase(), amount: Number(amount) }] })) })
  return (
    <Card title="Check a rate"><form className="grid gap-3 sm:grid-cols-4" onSubmit={(e) => { e.preventDefault(); m.mutate() }}><TextField label="State" value={state} onChange={(e) => setState(e.target.value)} /><TextField label="Class" value={klass} onChange={(e) => setKlass(e.target.value)} /><TextField label="Price incl. tax (INR)" value={amount} onChange={(e) => setAmount(e.target.value)} inputMode="decimal" /><div className="flex items-end"><Button type="submit" loading={m.isPending} disabled={!state.trim() || !(Number(amount) >= 0)}>Calculate</Button></div></form>
      {m.error && <div className="mt-2"><Alert>{toApiError(m.error).message}</Alert></div>}
      {m.data && <p className="mt-3 text-sm" data-testid="tax-result">{m.data.parts.map((p) => `${inr(p.taxableIncludingTax)} at ${p.ratePercent}% includes ${inr(p.tax)} tax`).join('; ')}</p>}</Card>
  )
}

function AddRate({ onClose }: { onClose: () => void }) {
  const qc = useQueryClient(); const toast = useToast(); const today = new Date().toISOString().slice(0, 10)
  const [f, setF] = useState({ state: '', taxClass: 'STANDARD', ratePercent: '', validFrom: today, validTo: '', reason: '' })
  const m = useMutation({ mutationFn: () => d(api.post('/api/admin/pricing/tax-rates', { country: 'IN', state: f.state.trim() || undefined, taxClass: f.taxClass.trim().toUpperCase(), ratePercent: Number(f.ratePercent), validFrom: f.validFrom, validTo: f.validTo || undefined, reason: f.reason.trim() || undefined })), onSuccess: () => { qc.invalidateQueries({ queryKey: ['tax-rates'] }); toast('success', 'Rate added'); onClose() } })
  const r = Number(f.ratePercent); const ok = /^[A-Za-z][A-Za-z0-9_]{1,29}$/.test(f.taxClass) && f.ratePercent !== '' && r >= 0 && r <= 100 && !!f.validFrom && (!f.validTo || f.validTo >= f.validFrom)
  return (
    <Modal title="Add a tax rate" onClose={onClose}><form className="space-y-3" onSubmit={(e) => { e.preventDefault(); m.mutate() }}>{m.error && <Alert>{toApiError(m.error).message}</Alert>}
      <div className="grid gap-3 sm:grid-cols-2"><TextField label="Tax class" value={f.taxClass} onChange={(e) => setF({ ...f, taxClass: e.target.value })} /><TextField label="State (empty = all India)" value={f.state} onChange={(e) => setF({ ...f, state: e.target.value })} /></div>
      <div className="grid gap-3 sm:grid-cols-3"><TextField label="Rate (%)" value={f.ratePercent} onChange={(e) => setF({ ...f, ratePercent: e.target.value })} inputMode="decimal" /><TextField label="Valid from" type="date" value={f.validFrom} onChange={(e) => setF({ ...f, validFrom: e.target.value })} /><TextField label="Valid to (optional)" type="date" value={f.validTo} onChange={(e) => setF({ ...f, validTo: e.target.value })} /></div>
      <TextField label="Reason (kept in the history)" value={f.reason} onChange={(e) => setF({ ...f, reason: e.target.value })} maxLength={200} />
      <div className="flex justify-end gap-2"><Button type="button" variant="secondary" onClick={onClose}>Cancel</Button><Button type="submit" loading={m.isPending} disabled={!ok}>Add</Button></div></form></Modal>
  )
}

function EndRate({ rate, busy, onClose, onSave }: { rate: Rate; busy: boolean; onClose: () => void; onSave: (v: { status?: string; validTo?: string; reason: string }) => void }) {
  const [mode, setMode] = useState<'end' | 'off'>('end'); const [to, setTo] = useState(new Date().toISOString().slice(0, 10)); const [reason, setReason] = useState('')
  return (
    <Modal title={`${rate.taxClass} ${Number(rate.ratePercent).toFixed(2)}%`} onClose={onClose}><div className="space-y-3">
      <SelectField label="What do you want to do?" value={mode} onChange={(e) => setMode(e.target.value as 'end' | 'off')}><option value="end">Set an end date</option><option value="off">Switch it off now</option></SelectField>
      {mode === 'end' && <TextField label="Last day it applies" type="date" value={to} min={rate.validFrom} onChange={(e) => setTo(e.target.value)} />}
      <TextField label="Reason (required)" value={reason} onChange={(e) => setReason(e.target.value)} maxLength={200} />
      <div className="flex justify-end gap-2"><Button variant="secondary" onClick={onClose}>Cancel</Button><Button loading={busy} disabled={reason.trim().length < 3} onClick={() => onSave(mode === 'off' ? { status: 'INACTIVE', reason: reason.trim() } : { validTo: to, reason: reason.trim() })}>Save</Button></div></div></Modal>
  )
}

function RateHistory({ rate, onClose }: { rate: Rate; onClose: () => void }) {
  const q = useQuery({ queryKey: ['tax-history', rate.id], queryFn: () => d(api.get<{ id: string; action: string; oldRate?: number; newRate?: number; reason?: string; changedBy: string; changedAt: string }[]>(`/api/admin/pricing/tax-rates/${rate.id}/history`)) })
  return <Modal title={`History of ${rate.taxClass} ${rate.state ?? 'India'}`} onClose={onClose}><ul className="space-y-1 text-sm">{q.data?.map((h) => <li key={h.id}>{new Date(h.changedAt).toLocaleString()} · <b>{h.action.toLowerCase()}</b>{h.newRate != null ? ` at ${h.newRate}%` : ''}{h.reason ? ` – ${h.reason}` : ''} <span className="font-mono text-xs text-slate-500">{h.changedBy.slice(0, 8)}</span></li>)}</ul></Modal>
}
