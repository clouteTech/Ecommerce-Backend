import { useState } from 'react'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { adminApi } from '../../services/adminApi'
import { toApiError } from '../../services/apiClient'
import { Alert, Badge, Button, Card, SelectField, TextField } from '../../components/ui'
import { ConfirmDialog, useToast } from '../../components/feedback'
import { DataTable, Pagination } from '../../components/Table'
import { useAppSelector } from '../../store'
import type { UserRow } from '../../types/admin'

const tone = (s: string) => (s === 'ACTIVE' ? 'green' : s === 'SUSPENDED' || s === 'LOCKED' ? 'red' : 'amber')

/** Shared by Admin and Super Admin. The server decides (ABAC) which accounts the caller may change. */
export default function UsersPage() {
  const qc = useQueryClient(); const toast = useToast()
  const me = useAppSelector((s) => s.auth.user)!
  const [q, setQ] = useState(''); const [type, setType] = useState(''); const [status, setStatus] = useState(''); const [page, setPage] = useState(0)
  const [target, setTarget] = useState<UserRow | null>(null)
  const list = useQuery({ queryKey: ['users', q, type, status, page], queryFn: () => adminApi.users({ q, type, status, page, size: 15 }), placeholderData: (p) => p })
  const change = useMutation({
    mutationFn: (u: UserRow) => adminApi.setUserStatus(u.id, u.status === 'SUSPENDED' ? 'ACTIVE' : 'SUSPENDED'),
    onSuccess: (u) => { qc.invalidateQueries({ queryKey: ['users'] }); toast('success', `${u.username} is now ${u.status}`); setTarget(null) },
    onError: (e) => { toast('error', toApiError(e).message); setTarget(null) },
  })
  const filters = (fn: (v: string) => void) => (e: { target: { value: string } }) => { fn(e.target.value); setPage(0) }
  return (
    <div className="space-y-4">
      <div><h1 className="text-2xl font-bold text-slate-900">Users</h1><p className="text-sm text-slate-500">Search accounts and suspend or reactivate them.</p></div>
      <Card>
        <div className="mb-4 grid gap-3 sm:grid-cols-3">
          <TextField label="Search" placeholder="username or email" value={q} onChange={filters(setQ)} />
          <SelectField label="Account type" value={type} onChange={filters(setType)}>
            <option value="">All</option><option>CUSTOMER</option><option>SELLER</option><option>ADMIN</option><option>SUPER_ADMIN</option>
          </SelectField>
          <SelectField label="Status" value={status} onChange={filters(setStatus)}>
            <option value="">All</option><option>ACTIVE</option><option>PENDING_VERIFICATION</option><option>SUSPENDED</option>
          </SelectField>
        </div>
        {list.error && <Alert>{toApiError(list.error).message}</Alert>}
        <DataTable loading={list.isLoading} rows={list.data?.items} rowKey={(u) => u.id} empty="No users match your filters."
          columns={[
            { header: 'User', cell: (u) => <div><div className="font-medium">{u.username}</div><div className="text-xs text-slate-500">{u.email}</div></div> },
            { header: 'Type', cell: (u) => <Badge tone="indigo">{u.userType}</Badge> },
            { header: 'Status', cell: (u) => <Badge tone={tone(u.status)}>{u.status}</Badge> },
            { header: 'Joined', cell: (u) => new Date(u.createdAt).toLocaleDateString() },
            { header: '', cell: (u) => u.id !== me.id && u.userType !== 'SUPER_ADMIN' && u.status !== 'PENDING_VERIFICATION' && (
              <Button variant={u.status === 'SUSPENDED' ? 'secondary' : 'danger'} onClick={() => setTarget(u)}>{u.status === 'SUSPENDED' ? 'Reactivate' : 'Suspend'}</Button>) },
          ]} />
        {list.data && <Pagination page={page} size={15} total={list.data.total} onPage={setPage} />}
      </Card>
      {target && <ConfirmDialog danger={target.status !== 'SUSPENDED'} title={target.status === 'SUSPENDED' ? 'Reactivate user' : 'Suspend user'}
        message={target.status === 'SUSPENDED' ? `Allow ${target.username} to sign in again?` : `Suspend ${target.username}? They will be signed out everywhere and cannot sign in.`}
        confirmLabel={target.status === 'SUSPENDED' ? 'Reactivate' : 'Suspend'} loading={change.isPending} onConfirm={() => change.mutate(target)} onCancel={() => setTarget(null)} />}
    </div>
  )
}