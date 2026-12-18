import { useState } from 'react'
import { Link } from 'react-router-dom'
import { useForm } from 'react-hook-form'
import { zodResolver } from '@hookform/resolvers/zod'
import { z } from 'zod'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { customerApi, type Address, type AddressInput } from '../../services/customerApi'
import { inr, publicImagePath } from '../../services/catalogApi'
import { toApiError } from '../../services/apiClient'
import { Alert, Badge, Button, Card, Spinner, TextField } from '../../components/ui'
import { ConfirmDialog, Modal, useToast } from '../../components/feedback'
import { Pagination } from '../../components/Table'
import SecureImage from '../../components/SecureImage'

const profileSchema = z.object({ fullName: z.string().trim().min(2, 'Enter your name').max(120), phone: z.string().trim().regex(/^(\+?[0-9]{10,15})?$/, '10-15 digits, optional +') })

function ProfileCard() {
  const qc = useQueryClient(); const toast = useToast(); const p = useQuery({ queryKey: ['customer-profile'], queryFn: customerApi.profile })
  const { register, handleSubmit, formState: { errors } } = useForm<z.infer<typeof profileSchema>>({ resolver: zodResolver(profileSchema), values: { fullName: p.data?.fullName ?? '', phone: p.data?.phone ?? '' } })
  const m = useMutation({ mutationFn: (v: z.infer<typeof profileSchema>) => customerApi.updateProfile({ fullName: v.fullName, phone: v.phone || undefined }), onSuccess: () => { qc.invalidateQueries({ queryKey: ['customer-profile'] }); qc.invalidateQueries({ queryKey: ['customer-activity'] }); toast('success', 'Profile saved') } })
  if (p.isLoading) return <Spinner />
  if (p.error) return <Alert>{toApiError(p.error).message}</Alert>
  return (
    <Card title="Personal details">
      <form onSubmit={handleSubmit((v) => m.mutate(v))} className="grid max-w-xl gap-4 sm:grid-cols-2" noValidate>
        {m.error && <div className="sm:col-span-2"><Alert>{toApiError(m.error).message}</Alert></div>}
        <TextField label="Full name" error={errors.fullName?.message} {...register('fullName')} />
        <TextField label="Phone" error={errors.phone?.message} {...register('phone')} />
        <div className="flex items-center gap-3 sm:col-span-2"><Button type="submit" loading={m.isPending}>Save details</Button><Badge tone={p.data?.status === 'ACTIVE' ? 'green' : 'red'}>{p.data?.status}</Badge></div>
      </form>
    </Card>
  )
}

function PreferencesCard() {
  const qc = useQueryClient(); const toast = useToast(); const q = useQuery({ queryKey: ['customer-prefs'], queryFn: customerApi.preferences })
  const m = useMutation({ mutationFn: customerApi.updatePreferences, onSuccess: () => { qc.invalidateQueries({ queryKey: ['customer-prefs'] }); toast('success', 'Preferences saved') }, onError: (e) => toast('error', toApiError(e).message) })
  if (!q.data) return q.error ? <Alert>{toApiError(q.error).message}</Alert> : <Spinner />
  const set = (k: 'marketingEmail' | 'orderUpdates' | 'priceAlerts') => (e: { target: { checked: boolean } }) => m.mutate({ ...q.data!, [k]: e.target.checked })
  return (
    <Card title="Communication preferences">
      <div className="space-y-2 text-sm">
        <label className="flex items-center gap-2"><input type="checkbox" checked={q.data.orderUpdates} onChange={set('orderUpdates')} />Order and delivery updates</label>
        <label className="flex items-center gap-2"><input type="checkbox" checked={q.data.priceAlerts} onChange={set('priceAlerts')} />Price drop alerts on saved products</label>
        <label className="flex items-center gap-2"><input type="checkbox" checked={q.data.marketingEmail} onChange={set('marketingEmail')} />Offers and promotions by email</label>
      </div>
    </Card>
  )
}

export function CustomerProfilePage() {
  const [page, setPage] = useState(0); const act = useQuery({ queryKey: ['customer-activity', page], queryFn: () => customerApi.activity(page), placeholderData: (p) => p })
  return (
    <div className="space-y-5"><h1 className="text-2xl font-bold text-slate-900">My profile</h1><ProfileCard /><PreferencesCard />
      <Card title="Recent account activity"><ul className="divide-y text-sm">{act.data?.items.map((a) => <li key={a.id} className="flex justify-between py-2"><span>{a.detail}</span><span className="text-xs text-slate-400">{new Date(a.createdAt).toLocaleString()}</span></li>)}</ul>
        {act.data && <Pagination page={page} size={10} total={act.data.total} onPage={setPage} />}</Card></div>
  )
}

const addrSchema = z.object({
  label: z.string().trim().max(30), recipientName: z.string().trim().min(2, 'Enter the recipient name').max(120), phone: z.string().trim().regex(/^\+?[0-9]{10,15}$/, '10-15 digits'),
  line1: z.string().trim().min(3, 'Enter the street address').max(150), line2: z.string().trim().max(150).optional(), city: z.string().trim().min(2, 'Enter the city').max(80),
  state: z.string().trim().min(2, 'Enter the state').max(60), postalCode: z.string().trim().regex(/^[1-9][0-9]{5}$/, 'Enter a 6-digit PIN code'), makeDefault: z.boolean(),
})

export function AddressModal({ address, onClose }: { address?: Address; onClose: () => void }) {
  const qc = useQueryClient(); const toast = useToast()
  const { register, handleSubmit, formState: { errors } } = useForm<z.infer<typeof addrSchema>>({ resolver: zodResolver(addrSchema), defaultValues: { label: address?.label ?? 'Home', recipientName: address?.recipientName ?? '', phone: address?.phone ?? '', line1: address?.line1 ?? '', line2: address?.line2 ?? '', city: address?.city ?? '', state: address?.state ?? '', postalCode: address?.postalCode ?? '', makeDefault: address?.defaultAddress ?? false } })
  const m = useMutation({ mutationFn: (v: AddressInput) => (address ? customerApi.updateAddress(address.id, v) : customerApi.addAddress(v)), onSuccess: () => { qc.invalidateQueries({ queryKey: ['addresses'] }); toast('success', address ? 'Address updated' : 'Address added'); onClose() } })
  return (
    <Modal title={address ? 'Edit address' : 'Add address'} onClose={onClose} wide>
      <form onSubmit={handleSubmit((v) => m.mutate({ ...v, line2: v.line2 || undefined }))} className="grid gap-3 sm:grid-cols-2" noValidate>
        {m.error && <div className="sm:col-span-2"><Alert>{toApiError(m.error).message}</Alert></div>}
        <TextField label="Label" placeholder="Home, Office" error={errors.label?.message} {...register('label')} /><TextField label="Recipient name" error={errors.recipientName?.message} {...register('recipientName')} />
        <TextField label="Phone" error={errors.phone?.message} {...register('phone')} /><TextField label="PIN code" inputMode="numeric" error={errors.postalCode?.message} {...register('postalCode')} />
        <div className="sm:col-span-2"><TextField label="Address line 1" error={errors.line1?.message} {...register('line1')} /></div>
        <div className="sm:col-span-2"><TextField label="Address line 2 (optional)" error={errors.line2?.message} {...register('line2')} /></div>
        <TextField label="City" error={errors.city?.message} {...register('city')} /><TextField label="State" error={errors.state?.message} {...register('state')} />
        <label className="flex items-center gap-2 text-sm sm:col-span-2"><input type="checkbox" {...register('makeDefault')} />Use as my default address</label>
        <div className="flex justify-end gap-2 sm:col-span-2"><Button variant="secondary" type="button" onClick={onClose}>Cancel</Button><Button type="submit" loading={m.isPending}>{address ? 'Save address' : 'Add address'}</Button></div>
      </form>
    </Modal>
  )
}

export function AddressesPage() {
  const qc = useQueryClient(); const toast = useToast(); const list = useQuery({ queryKey: ['addresses'], queryFn: customerApi.addresses })
  const [editing, setEditing] = useState<Address | 'new' | null>(null); const [removing, setRemoving] = useState<Address | null>(null)
  const del = useMutation({ mutationFn: (id: string) => customerApi.deleteAddress(id), onSuccess: () => { qc.invalidateQueries({ queryKey: ['addresses'] }); toast('success', 'Address removed'); setRemoving(null) }, onError: (e) => { toast('error', toApiError(e).message); setRemoving(null) } })
  return (
    <div className="space-y-4">
      <div className="flex flex-wrap items-center justify-between gap-2"><div><h1 className="text-2xl font-bold text-slate-900">Addresses</h1><p className="text-sm text-slate-500">Where we deliver your orders.</p></div><Button onClick={() => setEditing('new')}>Add address</Button></div>
      {list.isLoading ? <Spinner /> : list.error ? <Alert>{toApiError(list.error).message}</Alert> : list.data?.length === 0 ? <Card><p className="text-sm text-slate-500">You have no saved addresses.</p></Card> : (
        <div className="grid gap-4 md:grid-cols-2">{list.data?.map((a) => (
          <Card key={a.id}>
            <div className="mb-1 flex items-center justify-between"><span className="font-semibold">{a.label}</span>{a.defaultAddress && <Badge tone="green">Default</Badge>}</div>
            <p className="text-sm text-slate-700">{a.recipientName} · {a.phone}</p><p className="text-sm text-slate-600">{a.line1}{a.line2 ? `, ${a.line2}` : ''}<br />{a.city}, {a.state} {a.postalCode}</p>
            <div className="mt-3 flex gap-2"><Button variant="secondary" aria-label={`Edit ${a.label} address`} onClick={() => setEditing(a)}>Edit</Button><Button variant="danger" aria-label={`Remove ${a.label} address`} onClick={() => setRemoving(a)}>Remove</Button></div>
          </Card>))}</div>)}
      {editing && <AddressModal address={editing === 'new' ? undefined : editing} onClose={() => setEditing(null)} />}
      {removing && <ConfirmDialog danger title="Remove address" message={`Remove the ${removing.label} address?`} confirmLabel="Remove" loading={del.isPending} onConfirm={() => del.mutate(removing.id)} onCancel={() => setRemoving(null)} />}
    </div>
  )
}

export function WishlistPage() {
  const qc = useQueryClient(); const toast = useToast(); const list = useQuery({ queryKey: ['wishlist'], queryFn: customerApi.wishlist })
  const rm = useMutation({ mutationFn: (id: string) => customerApi.removeWish(id), onSuccess: () => { qc.invalidateQueries({ queryKey: ['wishlist'] }); qc.invalidateQueries({ queryKey: ['wishlist-ids'] }); toast('success', 'Removed from wishlist') }, onError: (e) => toast('error', toApiError(e).message) })
  return (
    <div className="space-y-4">
      <div><h1 className="text-2xl font-bold text-slate-900">Wishlist</h1><p className="text-sm text-slate-500">Products you saved for later.</p></div>
      {list.isLoading ? <Spinner /> : list.error ? <Alert>{toApiError(list.error).message}</Alert> : list.data?.length === 0 ? <Card><p className="text-sm text-slate-500">Your wishlist is empty. <Link to="/shop" className="text-indigo-600 hover:underline">Browse products</Link></p></Card> : (
        <div className="grid grid-cols-2 gap-4 md:grid-cols-4">{list.data?.map((w) => (
          <div key={w.productId} className="overflow-hidden rounded-xl border border-slate-200 bg-white">
            {w.product && w.product.status === 'PUBLISHED' ? <Link to={`/shop/products/${w.productId}`}><SecureImage isPublic path={w.product.primaryImageId ? publicImagePath(w.productId, w.product.primaryImageId) : null} alt={w.product.title} className="aspect-square w-full" /></Link> : <div className="flex aspect-square items-center justify-center bg-slate-100 text-xs text-slate-400">Unavailable</div>}
            <div className="space-y-1 p-3"><div className="line-clamp-2 text-sm font-medium">{w.product?.title ?? 'This product is no longer available'}</div>{w.product?.minPrice != null && <div className="font-bold">{inr(w.product.minPrice)}</div>}
              <Button variant="secondary" className="w-full" aria-label={`Remove ${w.product?.title ?? 'item'} from wishlist`} loading={rm.isPending && rm.variables === w.productId} onClick={() => rm.mutate(w.productId)}>Remove</Button></div>
          </div>))}</div>)}
    </div>
  )
}
