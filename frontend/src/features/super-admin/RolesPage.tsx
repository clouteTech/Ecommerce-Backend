import { useState } from 'react'
import { useForm } from 'react-hook-form'
import { zodResolver } from '@hookform/resolvers/zod'
import { z } from 'zod'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { adminApi } from '../../services/adminApi'
import { toApiError } from '../../services/apiClient'
import { Alert, Badge, Button, Card, SelectField, TextField } from '../../components/ui'
import { ConfirmDialog, Modal, useToast } from '../../components/feedback'
import { DataTable } from '../../components/Table'
import type { PermissionView, RoleView } from '../../types/admin'

const roleSchema = z.object({
  code: z.string().regex(/^[A-Z][A-Z0-9_]{2,39}$/, 'UPPER_SNAKE_CASE, 3-40 characters'),
  name: z.string().trim().min(2, 'Enter a name').max(80),
  description: z.string().trim().max(200),
})
type RoleForm = z.infer<typeof roleSchema>

function RoleFormModal({ existing, onClose }: { existing?: RoleView; onClose: () => void }) {
  const qc = useQueryClient(); const toast = useToast()
  const { register, handleSubmit, formState: { errors } } = useForm<RoleForm>({
    resolver: zodResolver(roleSchema), defaultValues: { code: existing?.code ?? '', name: existing?.name ?? '', description: existing?.description ?? '' } })
  const m = useMutation({
    mutationFn: (v: RoleForm) => existing
      ? adminApi.updateRole(existing.id, { name: v.name, description: v.description, status: existing.status, version: existing.version })
      : adminApi.createRole(v),
    onSuccess: () => { qc.invalidateQueries({ queryKey: ['roles'] }); toast('success', existing ? 'Role updated' : 'Role created'); onClose() },
  })
  return (
    <Modal title={existing ? `Edit ${existing.code}` : 'New role'} onClose={onClose}>
      <form onSubmit={handleSubmit((v) => m.mutate(v))} className="space-y-4" noValidate>
        {m.error && <Alert>{toApiError(m.error).message}</Alert>}
        <TextField label="Code" placeholder="PRODUCT_MANAGER" disabled={!!existing} error={errors.code?.message} {...register('code')} />
        <TextField label="Name" placeholder="Product Manager" error={errors.name?.message} {...register('name')} />
        <TextField label="Description" error={errors.description?.message} {...register('description')} />
        <div className="flex justify-end gap-2"><Button variant="secondary" type="button" onClick={onClose}>Cancel</Button><Button type="submit" loading={m.isPending}>{existing ? 'Save' : 'Create role'}</Button></div>
      </form>
    </Modal>
  )
}

/** All permissions grouped by resource. readOnly is the "View" action. */
function PermissionsModal({ role, readOnly, onClose }: { role: RoleView; readOnly: boolean; onClose: () => void }) {
  const qc = useQueryClient(); const toast = useToast()
  const perms = useQuery({ queryKey: ['permissions'], queryFn: adminApi.permissions })
  const [sel, setSel] = useState<Set<string>>(new Set(role.permissions))
  const locked = readOnly || role.code === 'SUPER_ADMIN' || role.status !== 'ACTIVE'
  const m = useMutation({ mutationFn: () => adminApi.setRolePermissions(role.id, [...sel]), onSuccess: () => { qc.invalidateQueries({ queryKey: ['roles'] }); toast('success', `Permissions of ${role.code} saved`); onClose() } })
  const toggle = (c: string) => setSel((s) => { const n = new Set(s); if (n.has(c)) n.delete(c); else n.add(c); return n })
  const groups = new Map<string, PermissionView[]>()
  for (const p of perms.data ?? []) if (!readOnly || sel.has(p.code)) groups.set(p.resource, [...(groups.get(p.resource) ?? []), p])
  return (
    <Modal title={`${readOnly ? 'Role' : 'Permissions'}: ${role.name}`} onClose={onClose} wide>
      {readOnly && <p className="text-sm text-slate-600">{role.description || 'No description.'} · {role.status} · {role.permissions.length} permissions</p>}
      {role.code === 'SUPER_ADMIN' && <Alert kind="info">The SUPER_ADMIN role always holds every permission and cannot be edited.</Alert>}
      {!readOnly && role.status !== 'ACTIVE' && <Alert kind="info">Activate the role before changing its permissions.</Alert>}
      {(perms.error || m.error) && <Alert>{toApiError(perms.error || m.error).message}</Alert>}
      <div className="mt-3 max-h-[60vh] space-y-3 overflow-y-auto">
        {[...groups].sort(([a], [b]) => a.localeCompare(b)).map(([resource, list]) => (
          <fieldset key={resource}>
            <legend className="mb-1 text-xs font-bold uppercase text-slate-500">{resource}</legend>
            <div className="grid gap-2 sm:grid-cols-2">
              {list.map((p) => {
                const disabled = locked || p.superAdminOnly || (p.status !== 'ACTIVE' && !sel.has(p.code))
                return (
                  <label key={p.id} className={`flex items-start gap-2 rounded-lg border p-2 text-sm ${disabled ? 'bg-slate-50 text-slate-400' : 'cursor-pointer hover:bg-indigo-50'}`}>
                    <input type="checkbox" className="mt-1" disabled={disabled} checked={role.code === 'SUPER_ADMIN' || sel.has(p.code)} onChange={() => toggle(p.code)} />
                    <span><span className="font-medium">{p.code}</span>{p.superAdminOnly && <span className="ml-1"><Badge tone="amber">Super Admin only</Badge></span>}{p.status !== 'ACTIVE' && <span className="ml-1"><Badge tone="red">Inactive</Badge></span>}<br /><span className="text-xs">{p.description}</span></span>
                  </label>
                )
              })}
            </div>
          </fieldset>
        ))}
      </div>
      <div className="mt-5 flex justify-end gap-2"><Button variant="secondary" onClick={onClose}>Close</Button>{!locked && <Button loading={m.isPending} onClick={() => m.mutate()}>Save permissions</Button>}</div>
    </Modal>
  )
}

export default function RolesPage() {
  const qc = useQueryClient(); const toast = useToast()
  const roles = useQuery({ queryKey: ['roles'], queryFn: adminApi.roles })
  const [search, setSearch] = useState(''); const [status, setStatus] = useState('')
  const [form, setForm] = useState<{ existing?: RoleView } | null>(null)
  const [perms, setPerms] = useState<{ role: RoleView; readOnly: boolean } | null>(null)
  const [deactivating, setDeactivating] = useState<RoleView | null>(null)
  const done = (message: string) => { qc.invalidateQueries({ queryKey: ['roles'] }); toast('success', message); setDeactivating(null) }
  const failed = (e: unknown) => { toast('error', toApiError(e).message); setDeactivating(null) }
  const deact = useMutation({ mutationFn: (id: string) => adminApi.deactivateRole(id), onSuccess: () => done('Role deactivated'), onError: failed })
  const activate = useMutation({ mutationFn: (r: RoleView) => adminApi.updateRole(r.id, { name: r.name, status: 'ACTIVE', version: r.version }), onSuccess: () => done('Role activated'), onError: failed })
  const rows = roles.data?.filter((r) => (!status || r.status === status) && `${r.code} ${r.name} ${r.description ?? ''}`.toLowerCase().includes(search.toLowerCase()))

  return (
    <div className="space-y-4">
      <div className="flex items-center justify-between">
        <div><h1 className="text-2xl font-bold text-slate-900">Roles</h1><p className="text-sm text-slate-500">A role is a named bundle of permissions.</p></div>
        <Button onClick={() => setForm({})}>New role</Button>
      </div>
      <Card>
        <div className="mb-3 flex flex-wrap gap-3">
          <TextField label="Search" placeholder="name, code or description" value={search} onChange={(e) => setSearch(e.target.value)} />
          <SelectField label="Status" value={status} onChange={(e) => setStatus(e.target.value)}><option value="">All</option><option value="ACTIVE">ACTIVE</option><option value="INACTIVE">INACTIVE</option></SelectField>
        </div>
        {roles.error && <Alert>{toApiError(roles.error).message}</Alert>}
        <DataTable loading={roles.isLoading} rows={rows} rowKey={(r) => r.id} empty="No roles match."
          columns={[
            { header: 'Role', cell: (r) => <div><div className="font-medium">{r.name}</div><div className="font-mono text-xs text-slate-500">{r.code}</div></div> },
            { header: 'Description', cell: (r) => r.description || '-' },
            { header: 'Status', cell: (r) => <Badge tone={r.status === 'ACTIVE' ? 'green' : 'red'}>{r.status}</Badge> },
            { header: 'Permissions', cell: (r) => <span>{r.permissions.length}</span> },
            { header: 'Created', cell: (r) => r.createdAt ? new Date(r.createdAt).toLocaleDateString() : '-' },
            { header: 'Actions', cell: (r) => (
              <div className="flex flex-wrap gap-2">
                <Button variant="ghost" onClick={() => setPerms({ role: r, readOnly: true })}>View</Button>
                {r.code !== 'SUPER_ADMIN' && <>
                  <Button variant="ghost" onClick={() => setForm({ existing: r })}>Edit</Button>
                  <Button variant="secondary" onClick={() => setPerms({ role: r, readOnly: false })}>Permissions</Button>
                </>}
                {!r.system && (r.status === 'ACTIVE'
                  ? <Button variant="danger" onClick={() => setDeactivating(r)}>Deactivate</Button>
                  : <Button variant="secondary" onClick={() => activate.mutate(r)}>Activate</Button>)}
              </div>) },
          ]} />
      </Card>
      {form && <RoleFormModal existing={form.existing} onClose={() => setForm(null)} />}
      {perms && <PermissionsModal role={perms.role} readOnly={perms.readOnly} onClose={() => setPerms(null)} />}
      {deactivating && <ConfirmDialog danger title="Deactivate role" message={`Deactivate ${deactivating.name}? A role that still has assigned users cannot be deactivated.`}
        confirmLabel="Deactivate" loading={deact.isPending} onConfirm={() => deact.mutate(deactivating.id)} onCancel={() => setDeactivating(null)} />}
    </div>
  )
}
