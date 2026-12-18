import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { Alert, Button, Card, Spinner } from '../../components/ui'
import { authApi } from '../../services/authApi'
import { toApiError } from '../../services/apiClient'

export default function SecurityPage() {
  const qc = useQueryClient()
  const sessions = useQuery({ queryKey: ['sessions'], queryFn: authApi.sessions })
  const revoke = useMutation({ mutationFn: authApi.revokeSession, onSuccess: () => qc.invalidateQueries({ queryKey: ['sessions'] }) })

  return (
    <div className="space-y-5">
      <h1 className="text-2xl font-bold text-slate-900">Account security</h1>
      <Card title="Signed-in devices">
        {sessions.isLoading && <Spinner />}
        {sessions.error && <Alert>{toApiError(sessions.error).message}</Alert>}
        {revoke.error && <Alert>{toApiError(revoke.error).message}</Alert>}
        {sessions.data?.length === 0 && <p className="text-sm text-slate-500">No active sessions.</p>}
        <ul className="divide-y divide-slate-100">
          {sessions.data?.map((s) => (
            <li key={s.id} className="flex flex-wrap items-center justify-between gap-2 py-3 text-sm">
              <div>
                <div className="font-medium text-slate-800">Session {s.id.slice(0, 8)}</div>
                <div className="text-xs text-slate-500">Started {new Date(s.createdAt).toLocaleString()} · expires {new Date(s.expiresAt).toLocaleString()}</div>
              </div>
              <Button variant="secondary" loading={revoke.isPending && revoke.variables === s.id} onClick={() => revoke.mutate(s.id)}>Sign out device</Button>
            </li>
          ))}
        </ul>
      </Card>
    </div>
  )
}