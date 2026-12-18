import { useState } from 'react'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { api, toApiError } from '../../services/apiClient'
import { Alert, Badge, Button, Card, SelectField, Spinner, TextField } from '../../components/ui'
import { Modal, useToast } from '../../components/feedback'

const d = <T,>(p: Promise<{ data: T }>) => p.then((r) => r.data)
const when = (v?: string | null) => (v ? new Date(v).toLocaleString() : '-')
const iso = (x: Date) => x.toISOString().slice(0, 10)

// ---------------- shipping label (seller) ----------------
interface Label { id: string; labelNumber: string; carrier: string; status: string; weightGrams: number; recipientName: string; addressText: string; postalCode: string; codAmount: number; generatedAt: string; cancelledAt?: string | null; cancelReason?: string | null; downloadCount: number }

export function ShippingLabelCard({ shipmentId, shipmentStatus }: { shipmentId: string; shipmentStatus: string }) {
  const qc = useQueryClient(); const toast = useToast(); const base = `/api/seller/shipments/${shipmentId}/label`; const [weight, setWeight] = useState('500'); const [cancel, setCancel] = useState(false); const [reason, setReason] = useState('')
  const q = useQuery({ queryKey: ['label', shipmentId], queryFn: () => d(api.get<Label[]>(base)) })
  const refresh = () => qc.invalidateQueries({ queryKey: ['label', shipmentId] })
  const gen = useMutation({ mutationFn: () => d(api.post<Label>(base, { weightGrams: Number(weight) })), onSuccess: () => { refresh(); toast('success', 'Label ready') }, onError: (e) => toast('error', toApiError(e).message) })
  const del = useMutation({ mutationFn: () => d(api.post<Label>(`${base}/cancel`, { reason: reason.trim() })), onSuccess: () => { refresh(); setCancel(false); setReason(''); toast('success', 'Label cancelled') }, onError: (e) => toast('error', toApiError(e).message) })
  const download = async (l: Label) => { try { const r = await api.get(`${base}/download`, { responseType: 'blob' }); const url = URL.createObjectURL(r.data as Blob); const a = document.createElement('a'); a.href = url; a.download = `${l.labelNumber}.pdf`; a.click(); URL.revokeObjectURL(url); refresh() } catch (e) { toast('error', toApiError(e).message) } }
  const active = q.data?.find((l) => l.status === 'ACTIVE'); const w = Number(weight); const canMake = shipmentStatus === 'CREATED' && !active
  return (
    <Card title="Shipping label">
      {q.isLoading ? <Spinner /> : <div className="space-y-3 text-sm">
        {active ? (
          <div className="rounded-lg border border-green-200 bg-green-50 p-3"><div className="flex flex-wrap items-center justify-between gap-2"><div><b>{active.labelNumber}</b> <Badge tone="green">active</Badge><p className="text-xs text-slate-600">{active.weightGrams} g · to {active.recipientName}, PIN {active.postalCode}{active.codAmount > 0 ? ` · collect Rs ${active.codAmount} on delivery` : ''}</p></div>
            <div className="flex gap-2"><Button onClick={() => void download(active)}>Download PDF</Button>{shipmentStatus === 'CREATED' && <Button variant="secondary" onClick={() => setCancel(true)}>Cancel label</Button>}</div></div>
            <p className="mt-1 text-xs text-slate-500">Downloaded {active.downloadCount} time(s). Print it and stick it on the parcel.</p></div>
        ) : canMake ? (
          <form className="flex flex-wrap items-end gap-3" onSubmit={(e) => { e.preventDefault(); gen.mutate() }}><div className="w-40"><TextField label="Parcel weight (grams)" value={weight} onChange={(e) => setWeight(e.target.value)} inputMode="numeric" /></div><Button type="submit" loading={gen.isPending} disabled={!(w >= 1 && w <= 50000)}>Generate label</Button></form>
        ) : <p className="text-slate-500">{shipmentStatus === 'CREATED' ? '' : 'A label can only be made before the parcel is picked up.'}</p>}
        {(q.data ?? []).filter((l) => l.status === 'CANCELLED').map((l) => <p key={l.id} className="text-xs text-slate-500">{l.labelNumber} cancelled {when(l.cancelledAt)}: {l.cancelReason}</p>)}
      </div>}
      {cancel && <Modal title="Cancel this label" onClose={() => setCancel(false)}><div className="space-y-3"><TextField label="Reason" value={reason} onChange={(e) => setReason(e.target.value)} maxLength={200} /><div className="flex justify-end gap-2"><Button variant="secondary" onClick={() => setCancel(false)}>Keep it</Button><Button variant="danger" loading={del.isPending} disabled={reason.trim().length < 3} onClick={() => del.mutate()}>Cancel label</Button></div></div></Modal>}
    </Card>
  )
}

// ---------------- return pickup ----------------
interface Pickup { id: string; pickupRef: string; status: string; pickupDate: string; timeSlot: string; addressText: string; postalCode: string; note?: string | null; events: { id: string; status: string; note: string; actor: string; createdAt: string }[] }
const SLOTS = ['09:00-12:00', '12:00-15:00', '15:00-18:00']
const TONE: Record<string, 'slate' | 'green' | 'red' | 'amber' | 'indigo'> = { SCHEDULED: 'indigo', PICKED_UP: 'amber', RECEIVED: 'green', FAILED: 'red', CANCELLED: 'slate' }

export function ReturnPickupCard({ returnId, returnStatus, scope }: { returnId: string; returnStatus: string; scope: 'customer' | 'seller' | 'admin' }) {
  const qc = useQueryClient(); const toast = useToast(); const base = `/api/${scope}/returns/${returnId}/pickups`
  const today = iso(new Date()); const max = iso(new Date(Date.now() + 7 * 86400000)); const [date, setDate] = useState(iso(new Date(Date.now() + 86400000))); const [slot, setSlot] = useState(SLOTS[0]); const [fail, setFail] = useState(false); const [why, setWhy] = useState(''); const [resched, setResched] = useState(false)
  const q = useQuery({ queryKey: ['pickups', scope, returnId], queryFn: () => d(api.get<Pickup[]>(base)) })
  const done = (msg: string) => { qc.invalidateQueries({ queryKey: ['pickups', scope, returnId] }); toast('success', msg) }
  const err = (e: unknown) => toast('error', toApiError(e).message)
  const book = useMutation({ mutationFn: () => d(api.post(base, { pickupDate: date, timeSlot: slot })), onSuccess: () => done('Pickup booked'), onError: err })
  const move = useMutation({ mutationFn: () => d(api.put(base, { pickupDate: date, timeSlot: slot })), onSuccess: () => { setResched(false); done('Pickup rescheduled') }, onError: err })
  const drop = useMutation({ mutationFn: () => d(api.post(`${base}/cancel`)), onSuccess: () => done('Pickup cancelled'), onError: err })
  const mark = useMutation({ mutationFn: (v: { status: string; note?: string }) => d(api.post(`${base}/status`, v)), onSuccess: () => { setFail(false); setWhy(''); done('Saved') }, onError: err })
  const all = q.data ?? []; const open = all.find((p) => p.status === 'SCHEDULED' || p.status === 'PICKED_UP'); const sched = all.find((p) => p.status === 'SCHEDULED'); const failed = all.filter((p) => p.status === 'FAILED').length
  if (scope !== 'customer' && all.length === 0 && returnStatus !== 'APPROVED') return null
  if (scope === 'customer' && all.length === 0 && returnStatus !== 'APPROVED') return null
  const picker = (
    <div className="flex flex-wrap items-end gap-3"><div className="w-44"><TextField label="Pickup date" type="date" value={date} min={today} max={max} onChange={(e) => setDate(e.target.value)} /></div><div className="w-44"><SelectField label="Time slot" value={slot} onChange={(e) => setSlot(e.target.value)}>{SLOTS.map((s) => <option key={s}>{s}</option>)}</SelectField></div></div>
  )
  return (
    <Card title="Pickup of the returned items">
      {q.isLoading ? <Spinner /> : <div className="space-y-3 text-sm">
        {q.error && <Alert>{toApiError(q.error).message}</Alert>}
        {scope === 'customer' && returnStatus === 'APPROVED' && !open && (failed >= 3 ? <Alert kind="info">Pickup failed 3 times. Please contact the seller to arrange another way to return the items.</Alert> : <div className="space-y-2">{failed > 0 && <Alert kind="info">The last pickup did not happen. You can book another.</Alert>}<p>Book a courier to collect the items from your delivery address.</p>{picker}<Button loading={book.isPending} onClick={() => book.mutate()}>Book pickup</Button></div>)}
        {all.map((p) => (
          <div key={p.id} className="rounded-lg border border-slate-200 p-3"><div className="flex flex-wrap items-center gap-2"><b>{p.pickupRef}</b><Badge tone={TONE[p.status] ?? 'slate'}>{p.status.toLowerCase().replace('_', ' ')}</Badge><span>{p.pickupDate} · {p.timeSlot}</span></div>
            <p className="text-xs text-slate-500">{p.addressText} – {p.postalCode}</p>
            <ol className="mt-2 space-y-0.5 text-xs text-slate-600">{p.events.map((e) => <li key={e.id}>{when(e.createdAt)} · {e.note}</li>)}</ol>
            {p.id === sched?.id && scope === 'customer' && <div className="mt-2 flex gap-2"><Button variant="secondary" onClick={() => setResched(true)}>Reschedule</Button><Button variant="secondary" loading={drop.isPending} onClick={() => drop.mutate()}>Cancel pickup</Button></div>}
            {p.id === sched?.id && scope !== 'customer' && <div className="mt-2 flex gap-2"><Button onClick={() => mark.mutate({ status: 'PICKED_UP' })} loading={mark.isPending}>Parcel collected</Button><Button variant="danger" onClick={() => setFail(true)}>Pickup failed</Button></div>}</div>))}
      </div>}
      {resched && <Modal title="Reschedule pickup" onClose={() => setResched(false)}><div className="space-y-3">{picker}<div className="flex justify-end gap-2"><Button variant="secondary" onClick={() => setResched(false)}>Close</Button><Button loading={move.isPending} onClick={() => move.mutate()}>Save</Button></div></div></Modal>}
      {fail && <Modal title="Pickup failed" onClose={() => setFail(false)}><div className="space-y-3"><TextField label="What happened?" value={why} onChange={(e) => setWhy(e.target.value)} maxLength={200} /><div className="flex justify-end gap-2"><Button variant="secondary" onClick={() => setFail(false)}>Close</Button><Button variant="danger" loading={mark.isPending} disabled={why.trim().length < 3} onClick={() => mark.mutate({ status: 'FAILED', note: why.trim() })}>Record failure</Button></div></div></Modal>}
    </Card>
  )
}
