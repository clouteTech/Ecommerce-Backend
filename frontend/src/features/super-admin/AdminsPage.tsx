import { useState } from 'react'
import { useNavigate } from 'react-router-dom'
import { useForm } from 'react-hook-form'
import { zodResolver } from '@hookform/resolvers/zod'
import { z } from 'zod'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { adminMgmtApi } from '../../services/adminMgmtApi'
import { toApiError } from '../../services/apiClient'
import { Alert, Badge, Button, Card, SelectField, TextField } from '../../components/ui'
import { Modal, useToast } from '../../components/feedback'
import { DataTable, Pagination } from '../../components/Table'

export const adminTone = (s: string) => (s === 'ACTIVE' ? 'green' : s === 'SUSPENDED' ? 'red' : s === 'INVITED' ? 'amber' : 'slate') as 'green' | 'red' | 'amber' | 'slate'

const schema = z.object({
  fullName: z.string().trim().min(2, 'Enter the full name').max(120),
  username: z.string().trim().regex(/^[A-Za-z0-9_.-]{3,100}$/, '3-100 letters, digits, . _ -'),
  email: z.string().trim().email('Enter a valid email'),
  phone: z.string().trim().regex(/^(\+?[0-9]{10,15})?$/, '10-15 digits, optional +').optional(),
})

function CreateAdminModal({ onClose }: { onClose: () => void }) {
  const qc = useQueryClient(); const toast = useToast()
  // One idempotency key per opened dialog: a double click or a retry after a network error can never create two admins.
  const [key] = useState(() => crypto.randomUUID())
  const { register, handleSubmit, formState: { errors } } = useForm<z.infer<typeof schema>>({ resolver: zodResolver(schema) })
  const m = useMutation({
    mutationFn: (v: z.infer<typeof schema>) => adminMgmtApi.create({ ...v, phone: v.phone || undefined }, key),
    onSuccess: (a) => { qc.invalidateQueries({ queryKey: ['admins'] }); qc.invalidateQueries({ queryKey: ['admin-stats'] }); toast('success', `${a.adminCode} created and invitation emailed`); onClose() },
  })
  return (
    <Modal title="Create admin and send invitation" onClose={onClose}>
      <form onSubmit={handleSubmit((v) => m.mutate(v))} className="space-y-4" noValidate>
        {m.error && <Alert>{toApiError(m.error).message}</Alert>}
        <TextField label="Full name" error={errors.fullName?.message} {...register('fullName')} />
        <TextField label="Username" error={errors.username?.message} {...register('username')} />
        <TextField label="Email" type="email" error={errors.email?.message} {...register('email')} />
        <TextField label="Phone (optional)" error={errors.phone?.message} {...register('phone')} />
        <p className="text-xs text-slate-500">The admin receives an email link to set a password and enrol an authenticator app. Nothing is active until they finish.</p>
        <div className="flex justify-end gap-2"><Button variant="secondary" type="button" onClick={onClose}>Cancel</Button><Button type="submit" loading={m.isPending}>Send invitation</Button></div>
      </form>
    </Modal>
  )
}

export default function AdminsPage() {
  const nav = useNavigate()
  const [q, setQ] = useState(''); const [status, setStatus] = useState(''); const [page, setPage] = useState(0); const [creating, setCreating] = useState(false)
  const list = useQuery({ queryKey: ['admins', q, status, page], queryFn: () => adminMgmtApi.list({ q, status, page, size: 15 }), placeholderData: (p) => p })
  return (
    <div className="space-y-4">
      <div className="flex flex-wrap items-center justify-between gap-2">
        <div><h1 className="text-2xl font-bold text-slate-900">Admins</h1><p className="text-sm text-slate-500">Invite administrators, manage their scope and status.</p></div>
        <Button onClick={() => setCreating(true)}>Invite admin</Button>
      </div>
      <Card>
        <div className="mb-4 grid gap-3 sm:grid-cols-2">
          <TextField label="Search" placeholder="name or admin code" value={q} onChange={(e) => { setQ(e.target.value); setPage(0) }} />
          <SelectField label="Status" value={status} onChange={(e) => { setStatus(e.target.value); setPage(0) }}>
            <option value="">All</option><option>INVITED</option><option>ACTIVE</option><option>SUSPENDED</option><option>PENDING</option>
          </SelectField>
        </div>
        {list.error && <Alert>{toApiError(list.error).message}</Alert>}
        <DataTable loading={list.isLoading} rows={list.data?.items} rowKey={(a) => a.id} empty="No admins match your filters."
          columns={[
            { header: 'Code', cell: (a) => <span className="font-mono text-xs">{a.adminCode}</span> },
            { header: 'Name', cell: (a) => <span className="font-medium">{a.fullName}</span> },
            { header: 'Status', cell: (a) => <Badge tone={adminTone(a.status)}>{a.status}</Badge> },
            { header: 'Created', cell: (a) => new Date(a.createdAt).toLocaleDateString() },
            { header: '', cell: (a) => <Button variant="secondary" onClick={() => nav(`/super-admin/admins/${a.id}`)}>View</Button> },
          ]} />
        {list.data && <Pagination page={page} size={15} total={list.data.total} onPage={setPage} />}
      </Card>
      {creating && <CreateAdminModal onClose={() => setCreating(false)} />}
    </div>
  )
}