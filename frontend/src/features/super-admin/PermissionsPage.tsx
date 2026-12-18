import { useState } from 'react'
import { useForm } from 'react-hook-form'
import { zodResolver } from '@hookform/resolvers/zod'
import { z } from 'zod'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { adminApi } from '../../services/adminApi'
import { toApiError } from '../../services/apiClient'
import { Alert, Badge, Button, Card, TextField } from '../../components/ui'
import { Modal, useToast } from '../../components/feedback'
import { DataTable } from '../../components/Table'
import type { PermissionView } from '../../types/admin'

const schema = z.object({
  code: z.string().regex(/^[A-Z][A-Z0-9_]{2,59}$/, 'UPPER_SNAKE_CASE, 3-60 characters'),
  name: z.string().trim().min(2, 'Enter a name').max(80),
  resource: z.string().regex(/^[A-Z][A-Z0-9_]{1,39}$/, 'UPPER_SNAKE_CASE, e.g. PRODUCT'),
  action: z.string().regex(/^[A-Z][A-Z0-9_]{1,19}$/, 'UPPER_SNAKE_CASE, e.g. EXPORT'),
  description: z.string().trim().min(3, 'Describe the permission').max(200),
  superAdminOnly: z.boolean(),
})
type Form = z.infer<typeof schema>

function PermissionModal({ existing, onClose }: { existing?: PermissionView; onClose: () => void }) {
  const qc = useQueryClient(); const toast = useToast()
  const { register, handleSubmit, formState: { errors } } = useForm<Form>({
    resolver: zodResolver(schema),
    defaultValues: existing ? { code: existing.code, name: existing.name, resource: existing.resource, action: existing.action, description: existing.description, superAdminOnly: existing.superAdminOnly } : { superAdminOnly: false } })
  const m = useMutation({
    mutationFn: (v: Form) => existing ? adminApi.updatePermission(existing.id, { description: v.description, name: v.name, resource: v.resource, action: v.action }) : adminApi.createPermission(v),
    onSuccess: () => { qc.invalidateQueries({ queryKey: ['permissions'] }); toast('success', existing ? 'Permission updated' : 'Permission created'); onClose() },
  })
  return (
    <Modal title={existing ? `Edit ${existing.code}` : 'New permission'} onClose={onClose}>
      <form onSubmit={handleSubmit((v) => m.mutate(v))} className="space-y-4" noValidate>
        {m.error && <Alert>{toApiError(m.error).message}</Alert>}
        {!existing && <Alert kind="info">A new permission changes nothing until a service checks its code. It can be granted to roles immediately.</Alert>}
        <TextField label="Code" placeholder="PRODUCT_EXPORT" disabled={!!existing} error={errors.code?.message} {...register('code')} />
        <TextField label="Name" placeholder="Export Products" error={errors.name?.message} {...register('name')} />
        <TextField label="Resource" placeholder="PRODUCT" error={errors.resource?.message} {...register('resource')} />
        <TextField label="Action" placeholder="EXPORT" error={errors.action?.message} {...register('action')} />
        <TextField label="Description" error={errors.description?.message} {...register('description')} />
        {!existing && <label className="flex items-center gap-2 text-sm"><input type="checkbox" {...register('superAdminOnly')} /> Only the Super Admin may hold this permission</label>}
        <div className="flex justify-end gap-2"><Button variant="secondary" type="button" onClick={onClose}>Cancel</Button><Button type="submit" loading={m.isPending}>Save</Button></div>
      </form>
    </Modal>
  )
}

function DetailModal({ permission, onClose }: { permission: PermissionView; onClose: () => void }) {
  const roles = useQuery({ queryKey: ['permission-roles', permission.id], queryFn: () => adminApi.permissionRoles(permission.id) })
  return (
    <Modal title={permission.code} onClose={onClose}>
      <p className="text-sm text-slate-600">{permission.description}</p>
      <p className="mt-1 text-xs text-slate-500">{permission.resource} · {permission.action} · {permission.status}{permission.system ? ' · built-in' : ''}</p>
      <h3 className="mt-4 text-sm font-semibold">Roles holding this permission</h3>
      {roles.error && <Alert>{toApiError(roles.error).message}</Alert>}
      <div className="mt-2 flex flex-wrap gap-2">{roles.isLoading ? 'Loading...' : roles.data?.length ? roles.data.map((r) => <Badge key={r.id} tone="indigo">{r.code}</Badge>) : <span className="text-sm text-slate-500">None.</span>}</div>
    </Modal>
  )
}

export default function PermissionsPage() {
  const qc = useQueryClient(); const toast = useToast()
  const perms = useQuery({ queryKey: ['permissions'], queryFn: adminApi.permissions })
  const [modal, setModal] = useState<{ existing?: PermissionView } | null>(null)
  const [viewing, setViewing] = useState<PermissionView | null>(null)
  const [filter, setFilter] = useState('')
  const toggle = useMutation({
    mutationFn: (p: PermissionView) => adminApi.setPermissionStatus(p.id, p.status === 'ACTIVE' ? 'INACTIVE' : 'ACTIVE'),
    onSuccess: (p) => { qc.invalidateQueries({ queryKey: ['permissions'] }); toast('success', `${p.code} is now ${p.status}`) },
    onError: (e) => toast('error', toApiError(e).message),
  })
  const rows = perms.data?.filter((p) => `${p.code} ${p.name} ${p.resource} ${p.description}`.toLowerCase().includes(filter.toLowerCase()))
  return (
    <div className="space-y-4">
      <div className="flex items-center justify-between">
        <div><h1 className="text-2xl font-bold text-slate-900">Permissions</h1><p className="text-sm text-slate-500">The catalogue of actions that can be granted to roles.</p></div>
        <Button onClick={() => setModal({})}>New permission</Button>
      </div>
      <Card>
        <div className="mb-3 max-w-xs"><TextField label="Search" placeholder="code, name or resource" value={filter} onChange={(e) => setFilter(e.target.value)} /></div>
        {perms.error && <Alert>{toApiError(perms.error).message}</Alert>}
        <DataTable loading={perms.isLoading} rows={rows} rowKey={(p) => p.id} empty="No permissions match."
          columns={[
            { header: 'Code', cell: (p) => <span className="font-mono text-xs">{p.code}</span> },
            { header: 'Name', cell: (p) => p.name },
            { header: 'Resource', cell: (p) => p.resource },
            { header: 'Action', cell: (p) => p.action },
            { header: 'Status', cell: (p) => <><Badge tone={p.status === 'ACTIVE' ? 'green' : 'red'}>{p.status}</Badge>{p.superAdminOnly && <span className="ml-1"><Badge tone="amber">Super Admin only</Badge></span>}</> },
            { header: 'Actions', cell: (p) => (
              <div className="flex gap-2">
                <Button variant="ghost" onClick={() => setViewing(p)}>View</Button>
                <Button variant="ghost" onClick={() => setModal({ existing: p })}>Edit</Button>
                {!p.system && <Button variant="secondary" onClick={() => toggle.mutate(p)}>{p.status === 'ACTIVE' ? 'Deactivate' : 'Activate'}</Button>}
              </div>) },
          ]} />
      </Card>
      {modal && <PermissionModal existing={modal.existing} onClose={() => setModal(null)} />}
      {viewing && <DetailModal permission={viewing} onClose={() => setViewing(null)} />}
    </div>
  )
}
