import { useState } from 'react'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { adminApi } from '../../services/adminApi'
import { toApiError } from '../../services/apiClient'
import { Alert, Badge, Button, Card, TextField } from '../../components/ui'
import { useToast } from '../../components/feedback'
import { DataTable } from '../../components/Table'
import type { UserRow } from '../../types/admin'

/** Keyed by user id in the parent, so the checkboxes always start from that user's current roles. */
function RoleEditor({ user, initial }: { user: UserRow; initial: string[] }) {
  const qc = useQueryClient(); const toast = useToast()
  const roles = useQuery({ queryKey: ['roles'], queryFn: adminApi.roles })
  const [sel, setSel] = useState<Set<string>>(new Set(initial))
  const save = useMutation({
    mutationFn: () => adminApi.replaceUserRoles(user.id, [...sel]),
    onSuccess: () => { for (const k of ['user-roles', 'effective', 'assignments']) qc.invalidateQueries({ queryKey: [k] }); toast('success', `Roles of ${user.username} saved`) },
  })
  const toggle = (id: string) => setSel((s) => { const n = new Set(s); if (n.has(id)) n.delete(id); else n.add(id); return n })
  return (
    <Card title={`Roles of ${user.username}`}>
      {(roles.error || save.error) && <Alert>{toApiError(roles.error || save.error).message}</Alert>}
      <div className="grid gap-2 sm:grid-cols-2">
        {roles.data?.filter((r) => r.code !== 'SUPER_ADMIN' && (r.status === 'ACTIVE' || sel.has(r.id))).map((r) => (
          <label key={r.id} className="flex cursor-pointer items-start gap-2 rounded-lg border p-2 text-sm hover:bg-indigo-50">
            <input type="checkbox" className="mt-1" checked={sel.has(r.id)} onChange={() => toggle(r.id)} />
            <span><span className="font-medium">{r.name}</span> <span className="font-mono text-xs text-slate-500">{r.code}</span>{r.status !== 'ACTIVE' && <span className="ml-1"><Badge tone="red">Inactive</Badge></span>}<br /><span className="text-xs">{r.permissions.length} permissions</span></span>
          </label>
        ))}
      </div>
      <div className="mt-4 flex justify-end"><Button loading={save.isPending} onClick={() => save.mutate()}>Save roles</Button></div>
    </Card>
  )
}

export default function UserRolesPage() {
  const [q, setQ] = useState(''); const [user, setUser] = useState<UserRow | null>(null)
  const users = useQuery({ queryKey: ['user-search', q], queryFn: () => adminApi.users({ q, type: '', status: 'ACTIVE', page: 0, size: 8 }), enabled: q.length >= 2 })
  const held = useQuery({ queryKey: ['user-roles', user?.id], queryFn: () => adminApi.userRoles(user!.id), enabled: !!user })
  const access = useQuery({ queryKey: ['effective', user?.id], queryFn: () => adminApi.effectivePermissions(user!.id), enabled: !!user })
  return (
    <div className="space-y-4">
      <div><h1 className="text-2xl font-bold text-slate-900">User roles</h1><p className="text-sm text-slate-500">Choose a user, set their roles and check what they can do. Changes apply to their next request.</p></div>
      <Card>
        <div className="max-w-sm"><TextField label="Find user (name or email)" hint="Type at least 2 characters" value={q} onChange={(e) => setQ(e.target.value)} /></div>
        {users.error && <Alert>{toApiError(users.error).message}</Alert>}
        <ul className="mt-2 divide-y text-sm">
          {users.data?.items.map((u) => (
            <li key={u.id}><button type="button" aria-pressed={user?.id === u.id} onClick={() => setUser(u)} className={`w-full px-2 py-2 text-left hover:bg-indigo-50 ${user?.id === u.id ? 'bg-indigo-50 font-medium' : ''}`}>{u.username} · {u.email} <Badge>{u.userType}</Badge></button></li>
          ))}
        </ul>
      </Card>
      {user && held.error && <Alert>{toApiError(held.error).message}</Alert>}
      {user && held.data && <RoleEditor key={`${user.id}:${held.dataUpdatedAt}`} user={user} initial={held.data.map((r) => r.roleId)} />}
      {user && (
        <Card title="Effective permissions">
          {access.error && <Alert>{toApiError(access.error).message}</Alert>}
          <DataTable loading={access.isLoading} rows={access.data?.permissions} rowKey={(p) => p.code} empty="This user has no permissions."
            columns={[
              { header: 'Permission', cell: (p) => <span className="font-mono text-xs">{p.code}</span> },
              { header: 'Resource', cell: (p) => p.resource },
              { header: 'Action', cell: (p) => p.action },
              { header: 'Granted by', cell: (p) => <div className="flex flex-wrap gap-1">{p.viaRoles.map((r) => <Badge key={r} tone="indigo">{r}</Badge>)}</div> },
            ]} />
        </Card>
      )}
    </div>
  )
}
