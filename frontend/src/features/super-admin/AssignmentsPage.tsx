import { useState } from 'react'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { adminApi } from '../../services/adminApi'
import { toApiError } from '../../services/apiClient'
import { Alert, Badge, Button, Card, SelectField, TextField } from '../../components/ui'
import { ConfirmDialog, Modal, useToast } from '../../components/feedback'
import { DataTable, Pagination } from '../../components/Table'
import type { AssignmentView } from '../../types/admin'

function AssignModal({ onClose }: { onClose: () => void }) {
  const qc = useQueryClient(); const toast = useToast()
  const [q, setQ] = useState(''); const [userId, setUserId] = useState(''); const [roleId, setRoleId] = useState('')
  const users = useQuery({ queryKey: ['user-search', q], queryFn: () => adminApi.users({ q, type: '', status: 'ACTIVE', page: 0, size: 10 }), enabled: q.length >= 2 })
  const roles = useQuery({ queryKey: ['roles'], queryFn: adminApi.roles })
  const m = useMutation({ mutationFn: () => adminApi.assign({ userId, roleId }), onSuccess: () => { qc.invalidateQueries({ queryKey: ['assignments'] }); toast('success', 'Role assigned'); onClose() } })
  return (
    <Modal title="Assign role" onClose={onClose}>
      <div className="space-y-4">
        {m.error && <Alert>{toApiError(m.error).message}</Alert>}
        <TextField label="Find user (name or email)" value={q} onChange={(e) => { setQ(e.target.value); setUserId('') }} hint="Type at least 2 characters" />
        <SelectField label="User" value={userId} onChange={(e) => setUserId(e.target.value)} size={Math.min(5, (users.data?.items.length ?? 0) + 1)}>
          <option value="">{users.isFetching ? 'Searching…' : 'Select a user'}</option>
          {users.data?.items.map((u) => <option key={u.id} value={u.id}>{u.username} · {u.email} ({u.userType})</option>)}
        </SelectField>
        <SelectField label="Role" value={roleId} onChange={(e) => setRoleId(e.target.value)}>
          <option value="">Select a role</option>
          {roles.data?.filter((r) => r.status === 'ACTIVE' && r.code !== 'SUPER_ADMIN').map((r) => <option key={r.id} value={r.id}>{r.name} ({r.code})</option>)}
        </SelectField>
        <div className="flex justify-end gap-2"><Button variant="secondary" onClick={onClose}>Cancel</Button><Button disabled={!userId || !roleId} loading={m.isPending} onClick={() => m.mutate()}>Assign</Button></div>
      </div>
    </Modal>
  )
}

export default function AssignmentsPage() {
  const qc = useQueryClient(); const toast = useToast()
  const [page, setPage] = useState(0); const [activeOnly, setActiveOnly] = useState(true)
  const [assigning, setAssigning] = useState(false); const [revoking, setRevoking] = useState<AssignmentView | null>(null)
  const list = useQuery({ queryKey: ['assignments', page, activeOnly], queryFn: () => adminApi.assignments({ activeOnly, page, size: 15 }) })
  const rev = useMutation({
    mutationFn: (id: string) => adminApi.revoke(id),
    onSuccess: () => { qc.invalidateQueries({ queryKey: ['assignments'] }); toast('success', 'Assignment revoked'); setRevoking(null) },
    onError: (e) => { toast('error', toApiError(e).message); setRevoking(null) },
  })
  return (
    <div className="space-y-4">
      <div className="flex items-center justify-between">
        <div><h1 className="text-2xl font-bold text-slate-900">Role assignments</h1><p className="text-sm text-slate-500">Who holds which role. Nobody can assign a role to themselves.</p></div>
        <Button onClick={() => setAssigning(true)}>Assign role</Button>
      </div>
      <Card>
        <label className="mb-3 flex items-center gap-2 text-sm"><input type="checkbox" checked={activeOnly} onChange={(e) => { setActiveOnly(e.target.checked); setPage(0) }} /> Active assignments only</label>
        {list.error && <Alert>{toApiError(list.error).message}</Alert>}
        <DataTable loading={list.isLoading} rows={list.data?.items} rowKey={(a) => a.id}
          columns={[
            { header: 'User id', cell: (a) => <span className="font-mono text-xs">{a.userId}</span> },
            { header: 'Role', cell: (a) => <Badge tone="indigo">{a.roleCode}</Badge> },
            { header: 'Assigned', cell: (a) => new Date(a.assignedAt).toLocaleString() },
            { header: 'Status', cell: (a) => a.revokedAt ? <Badge tone="red">Revoked</Badge> : <Badge tone="green">Active</Badge> },
            { header: '', cell: (a) => !a.revokedAt && <Button variant="ghost" onClick={() => setRevoking(a)}>Revoke</Button> },
          ]} />
        {list.data && <Pagination page={page} size={15} total={list.data.total} onPage={setPage} />}
      </Card>
      {assigning && <AssignModal onClose={() => setAssigning(false)} />}
      {revoking && <ConfirmDialog danger title="Revoke role" message={`Remove the ${revoking.roleCode} role from this user? Their permissions change immediately.`} confirmLabel="Revoke"
        loading={rev.isPending} onConfirm={() => rev.mutate(revoking.id)} onCancel={() => setRevoking(null)} />}
    </div>
  )
}