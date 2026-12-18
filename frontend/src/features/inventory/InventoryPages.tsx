import { useState } from 'react'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { inventoryApi, sellerStock, type StockItem } from '../../services/inventoryApi'
import { toApiError } from '../../services/apiClient'
import { Alert, Badge, Button, Card, SelectField, TextField } from '../../components/ui'
import { Modal, useToast } from '../../components/feedback'
import { DataTable, Pagination } from '../../components/Table'

const typeTone = (t: string) => (t === 'RECEIPT' || t === 'RETURN' || t === 'RELEASE' ? 'green' : t === 'SHIPMENT' || t === 'RESERVE' ? 'amber' : 'slate') as 'green' | 'amber' | 'slate'

function Summary({ scope }: { scope: 'seller' | 'admin' }) {
  const s = useQuery({ queryKey: ['inv-summary', scope], queryFn: inventoryApi(scope).summary })
  const tiles: [keyof NonNullable<typeof s.data>, string][] = [['skus', 'Stock records'], ['unitsOnHand', 'Units on hand'], ['unitsReserved', 'Units reserved'], ['lowStock', 'Low stock'], ['outOfStock', 'Out of stock']]
  return <div className="grid gap-3 sm:grid-cols-2 lg:grid-cols-5">{tiles.map(([k, l]) => <Card key={k}><p className="text-3xl font-bold text-slate-900">{s.data ? s.data[k] : '-'}</p><p className="text-xs text-slate-500">{l}</p></Card>)}</div>
}

function MovementsModal({ scope, item, onClose }: { scope: 'seller' | 'admin'; item?: StockItem; onClose: () => void }) {
  const [page, setPage] = useState(0); const [type, setType] = useState('')
  const q = useQuery({ queryKey: ['inv-moves', scope, item?.id, type, page], queryFn: () => inventoryApi(scope).movements({ itemId: item?.id, type: item ? undefined : type, page, size: 10 }), placeholderData: (p) => p })
  return (
    <Modal title={item ? `Stock history: ${item.sku}` : 'Recent stock movements'} onClose={onClose} wide>
      {!item && <div className="mb-3 w-56"><SelectField label="Movement type" value={type} onChange={(e) => { setType(e.target.value); setPage(0) }}><option value="">All</option>{['RECEIPT', 'ADJUSTMENT', 'RESERVE', 'RELEASE', 'SHIPMENT', 'RETURN'].map((t) => <option key={t}>{t}</option>)}</SelectField></div>}
      {q.error && <Alert>{toApiError(q.error).message}</Alert>}
      <DataTable loading={q.isLoading} rows={q.data?.items} rowKey={(m) => m.id} empty="No movements yet."
        columns={[{ header: 'When', cell: (m) => new Date(m.createdAt).toLocaleString() }, { header: 'SKU', cell: (m) => <span className="font-mono text-xs">{m.sku}</span> }, { header: 'Type', cell: (m) => <Badge tone={typeTone(m.type)}>{m.type}</Badge> },
          { header: 'Qty', cell: (m) => <span className={m.quantity < 0 ? 'text-red-600' : 'text-green-700'}>{m.quantity > 0 ? '+' : ''}{m.quantity}</span> }, { header: 'Reference', cell: (m) => m.reference }]} />
      {q.data && <Pagination page={page} size={10} total={q.data.total} onPage={setPage} />}
    </Modal>
  )
}

function ReceiveModal({ warehouses, onClose }: { warehouses: string[]; onClose: () => void }) {
  const qc = useQueryClient(); const toast = useToast()
  const [sku, setSku] = useState(''); const [wh, setWh] = useState(warehouses[0] ?? 'MAIN'); const [qty, setQty] = useState(''); const [ref, setRef] = useState('')
  const n = Number(qty); const bad = !/^[A-Za-z0-9-]{3,40}$/.test(sku.trim()) || !Number.isInteger(n) || n < 1
  const m = useMutation({ mutationFn: () => sellerStock.receive({ sku: sku.trim(), warehouse: wh.trim() || undefined, quantity: n, reference: ref || undefined }), onSuccess: (i) => { qc.invalidateQueries({ queryKey: ['inv'] }); qc.invalidateQueries({ queryKey: ['inv-summary'] }); toast('success', `${i.sku}: ${i.onHand} on hand`); onClose() } })
  return (
    <Modal title="Receive stock" onClose={onClose}>
      <form className="space-y-4" onSubmit={(e) => { e.preventDefault(); m.mutate() }}>
        {m.error && <Alert>{toApiError(m.error).message}</Alert>}
        <TextField label="SKU" value={sku} onChange={(e) => setSku(e.target.value)} hint="Must be a variant SKU of one of your products" />
        <TextField label="Warehouse" list="wh-list" value={wh} onChange={(e) => setWh(e.target.value)} hint="A code such as WH-MUM-01; a new code creates a new warehouse" />
        <datalist id="wh-list">{warehouses.map((w) => <option key={w} value={w} />)}</datalist>
        <TextField label="Quantity" inputMode="numeric" value={qty} onChange={(e) => setQty(e.target.value.replace(/[^0-9]/g, ''))} />
        <TextField label="Reference (optional)" value={ref} onChange={(e) => setRef(e.target.value)} maxLength={100} />
        <div className="flex justify-end gap-2"><Button variant="secondary" type="button" onClick={onClose}>Cancel</Button><Button type="submit" disabled={bad} loading={m.isPending}>Receive stock</Button></div>
      </form>
    </Modal>
  )
}

function AdjustModal({ item, onClose }: { item: StockItem; onClose: () => void }) {
  const qc = useQueryClient(); const toast = useToast()
  const [delta, setDelta] = useState(''); const [reason, setReason] = useState('')
  const n = Number(delta); const bad = !Number.isInteger(n) || n === 0 || reason.trim().length < 3
  const m = useMutation({ mutationFn: () => sellerStock.adjust(item.id, { delta: n, reason: reason.trim() }), onSuccess: (i) => { qc.invalidateQueries({ queryKey: ['inv'] }); qc.invalidateQueries({ queryKey: ['inv-summary'] }); toast('success', `${i.sku} now has ${i.onHand} on hand`); onClose() } })
  return (
    <Modal title={`Adjust stock: ${item.sku}`} onClose={onClose}>
      <form className="space-y-4" onSubmit={(e) => { e.preventDefault(); m.mutate() }}>
        {m.error && <Alert>{toApiError(m.error).message}</Alert>}
        <p className="text-sm text-slate-600">On hand {item.onHand} · reserved {item.reserved} · available {item.available}. Stock can never go below the reserved quantity.</p>
        <TextField label="Change (+ to add, - to remove)" inputMode="numeric" value={delta} onChange={(e) => setDelta(e.target.value.replace(/[^0-9-]/g, ''))} />
        <TextField label="Reason" value={reason} onChange={(e) => setReason(e.target.value)} maxLength={100} />
        <div className="flex justify-end gap-2"><Button variant="secondary" type="button" onClick={onClose}>Cancel</Button><Button type="submit" disabled={bad} loading={m.isPending}>Save adjustment</Button></div>
      </form>
    </Modal>
  )
}

function ThresholdModal({ item, onClose }: { item: StockItem; onClose: () => void }) {
  const qc = useQueryClient(); const toast = useToast(); const [v, setV] = useState(String(item.lowStockThreshold))
  const m = useMutation({ mutationFn: () => sellerStock.threshold(item.id, Number(v)), onSuccess: () => { qc.invalidateQueries({ queryKey: ['inv'] }); qc.invalidateQueries({ queryKey: ['inv-summary'] }); toast('success', 'Low-stock alert level saved'); onClose() } })
  return (
    <Modal title={`Low-stock alert: ${item.sku}`} onClose={onClose}>
      <form className="space-y-4" onSubmit={(e) => { e.preventDefault(); m.mutate() }}>
        {m.error && <Alert>{toApiError(m.error).message}</Alert>}
        <TextField label="Alert when available stock is at or below" inputMode="numeric" value={v} onChange={(e) => setV(e.target.value.replace(/[^0-9]/g, ''))} />
        <div className="flex justify-end gap-2"><Button variant="secondary" type="button" onClick={onClose}>Cancel</Button><Button type="submit" disabled={v === ''} loading={m.isPending}>Save</Button></div>
      </form>
    </Modal>
  )
}

export function InventoryPage({ scope }: { scope: 'seller' | 'admin' }) {
  const api = inventoryApi(scope); const seller = scope === 'seller'
  const [q, setQ] = useState(''); const [warehouse, setWarehouse] = useState(''); const [lowOnly, setLowOnly] = useState(false); const [page, setPage] = useState(0)
  const [modal, setModal] = useState<{ kind: 'receive' | 'adjust' | 'threshold' | 'history' | 'all'; item?: StockItem } | null>(null)
  const whs = useQuery({ queryKey: ['inv-wh', scope], queryFn: api.warehouses })
  const list = useQuery({ queryKey: ['inv', scope, q, warehouse, lowOnly, page], queryFn: () => api.list({ q, warehouse, lowOnly, page, size: 15 }), placeholderData: (p) => p })
  const close = () => setModal(null)
  return (
    <div className="space-y-4">
      <div className="flex flex-wrap items-center justify-between gap-2">
        <div><h1 className="text-2xl font-bold text-slate-900">Inventory</h1><p className="text-sm text-slate-500">{seller ? 'Receive and adjust stock in your warehouses.' : 'Platform-wide stock monitoring (read-only).'}</p></div>
        <div className="flex gap-2"><Button variant="secondary" onClick={() => setModal({ kind: 'all' })}>Stock movements</Button>{seller && <Button onClick={() => setModal({ kind: 'receive' })}>Receive stock</Button>}</div>
      </div>
      <Summary scope={scope} />
      <Card>
        <div className="mb-4 grid gap-3 sm:grid-cols-3">
          <TextField label="Search SKU" value={q} onChange={(e) => { setQ(e.target.value); setPage(0) }} />
          <SelectField label="Warehouse" value={warehouse} onChange={(e) => { setWarehouse(e.target.value); setPage(0) }}><option value="">All warehouses</option>{whs.data?.map((w) => <option key={w}>{w}</option>)}</SelectField>
          <label className="flex items-center gap-2 self-end pb-2 text-sm"><input type="checkbox" checked={lowOnly} onChange={(e) => { setLowOnly(e.target.checked); setPage(0) }} />Low stock only</label>
        </div>
        {list.error && <Alert>{toApiError(list.error).message}</Alert>}
        <DataTable loading={list.isLoading} rows={list.data?.items} rowKey={(i) => i.id} empty="No stock records match your filters."
          columns={[
            { header: 'SKU', cell: (i) => <span className="font-mono text-xs">{i.sku}</span> },
            { header: 'Warehouse', cell: (i) => i.warehouseCode },
            { header: 'On hand', cell: (i) => i.onHand }, { header: 'Reserved', cell: (i) => i.reserved },
            { header: 'Available', cell: (i) => <span className="font-semibold">{i.available}</span> },
            { header: 'Level', cell: (i) => i.available <= 0 ? <Badge tone="red">Out of stock</Badge> : i.lowStock ? <Badge tone="amber">Low (≤ {i.lowStockThreshold})</Badge> : <Badge tone="green">OK</Badge> },
            { header: '', cell: (i) => <div className="flex gap-1"><Button variant="secondary" onClick={() => setModal({ kind: 'history', item: i })}>History</Button>
              {seller && <><Button variant="secondary" onClick={() => setModal({ kind: 'adjust', item: i })}>Adjust</Button><Button variant="secondary" onClick={() => setModal({ kind: 'threshold', item: i })}>Alert level</Button></>}</div> },
          ]} />
        {list.data && <Pagination page={page} size={15} total={list.data.total} onPage={setPage} />}
      </Card>
      {modal?.kind === 'receive' && <ReceiveModal warehouses={whs.data ?? []} onClose={close} />}
      {modal?.kind === 'adjust' && modal.item && <AdjustModal item={modal.item} onClose={close} />}
      {modal?.kind === 'threshold' && modal.item && <ThresholdModal item={modal.item} onClose={close} />}
      {modal?.kind === 'history' && <MovementsModal scope={scope} item={modal.item} onClose={close} />}
      {modal?.kind === 'all' && <MovementsModal scope={scope} onClose={close} />}
    </div>
  )
}
export const SellerInventoryPage = () => <InventoryPage scope="seller" />
export const AdminInventoryPage = () => <InventoryPage scope="admin" />
