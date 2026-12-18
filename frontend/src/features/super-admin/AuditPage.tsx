import { useState } from 'react'
import { useQuery } from '@tanstack/react-query'
import { adminApi } from '../../services/adminApi'
import { toApiError } from '../../services/apiClient'
import { Alert, Badge, Card } from '../../components/ui'
import { DataTable, Pagination } from '../../components/Table'

export default function AuditPage() {
  const [page, setPage] = useState(0)
  const q = useQuery({ queryKey: ['perm-audit', page], queryFn: () => adminApi.audit(page, 20) })
  return (
    <div className="space-y-4">
      <div><h1 className="text-2xl font-bold text-slate-900">Permission audit</h1><p className="text-sm text-slate-500">Every change to roles, permissions, assignments and policies. Entries are never edited.</p></div>
      <Card>
        {q.error && <Alert>{toApiError(q.error).message}</Alert>}
        <DataTable loading={q.isLoading} rows={q.data?.items} rowKey={(a) => a.id} empty="No changes recorded yet."
          columns={[
            { header: 'When', cell: (a) => new Date(a.createdAt).toLocaleString() },
            { header: 'Action', cell: (a) => <Badge tone="indigo">{a.changeType}</Badge> },
            { header: 'By', cell: (a) => <span className="font-mono text-xs">{a.actorUserId.slice(0, 8)}</span> },
            { header: 'Target user', cell: (a) => a.targetUserId ? <span className="font-mono text-xs">{a.targetUserId.slice(0, 8)}</span> : '-' },
            { header: 'Before → after', cell: (a) => <code className="block max-w-md whitespace-pre-wrap break-all text-xs">{a.before ? JSON.stringify(a.before) + ' → ' : ''}{a.after ? JSON.stringify(a.after) : ''}</code> },
          ]} />
        {q.data && <Pagination page={page} size={20} total={q.data.total} onPage={setPage} />}
      </Card>
    </div>
  )
}