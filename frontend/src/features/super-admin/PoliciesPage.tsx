import { useState } from 'react'
import { useForm } from 'react-hook-form'
import { zodResolver } from '@hookform/resolvers/zod'
import { z } from 'zod'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { adminApi } from '../../services/adminApi'
import { toApiError } from '../../services/apiClient'
import { Alert, Badge, Button, Card, SelectField, TextField } from '../../components/ui'
import { Modal, useToast } from '../../components/feedback'
import { DataTable } from '../../components/Table'
import type { PolicyView } from '../../types/admin'

const schema = z.object({
  code: z.string().regex(/^[A-Z][A-Z0-9_]{2,59}$/, 'UPPER_SNAKE_CASE'),
  permissionCode: z.string().min(1, 'Choose a permission'),
  effect: z.enum(['ALLOW', 'DENY']),
  priority: z.coerce.number().int().min(0).max(10000),
  status: z.enum(['ACTIVE', 'INACTIVE']),
  condition: z.string().superRefine((s, ctx) => {
    try { const v = JSON.parse(s); if (typeof v !== 'object' || v === null || Array.isArray(v) || Object.keys(v).length === 0) ctx.addIssue({ code: 'custom', message: 'Enter a non-empty JSON object' }) }
    catch { ctx.addIssue({ code: 'custom', message: 'Not valid JSON' }) }
  }),
})
type Form = z.infer<typeof schema>

function PolicyModal({ existing, onClose }: { existing?: PolicyView; onClose: () => void }) {
  const qc = useQueryClient(); const toast = useToast()
  const perms = useQuery({ queryKey: ['permissions'], queryFn: adminApi.permissions })
  const { register, handleSubmit, formState: { errors } } = useForm<z.input<typeof schema>, unknown, Form>({
    resolver: zodResolver(schema),
    defaultValues: existing ? { code: existing.code, permissionCode: existing.permissionCode, effect: existing.effect, priority: existing.priority, status: existing.status as 'ACTIVE', condition: JSON.stringify(existing.condition, null, 2) }
      : { effect: 'ALLOW', priority: 100, status: 'ACTIVE', condition: '{\n  "subject.userType": "ADMIN"\n}' } })
  const m = useMutation({
    mutationFn: (v: Form) => existing
      ? adminApi.updatePolicy(existing.id, { effect: v.effect, condition: JSON.parse(v.condition), priority: v.priority, status: v.status })
      : adminApi.createPolicy({ code: v.code, permissionCode: v.permissionCode, effect: v.effect, condition: JSON.parse(v.condition), priority: v.priority }),
    onSuccess: () => { qc.invalidateQueries({ queryKey: ['policies'] }); toast('success', 'Policy saved'); onClose() },
  })
  return (
    <Modal title={existing ? `Edit ${existing.code}` : 'New access policy'} onClose={onClose} wide>
      <form onSubmit={handleSubmit((v) => m.mutate(v))} className="space-y-4" noValidate>
        {m.error && <Alert>{toApiError(m.error).message}</Alert>}
        <div className="grid gap-4 sm:grid-cols-2">
          <TextField label="Code" disabled={!!existing} error={errors.code?.message} {...register('code')} />
          <SelectField label="Permission" disabled={!!existing} error={errors.permissionCode?.message} {...register('permissionCode')}>
            <option value="">Select…</option>{perms.data?.map((p) => <option key={p.id} value={p.code}>{p.code}</option>)}
          </SelectField>
          <SelectField label="Effect" {...register('effect')}><option value="ALLOW">ALLOW (restrict to matching requests)</option><option value="DENY">DENY (block matching requests)</option></SelectField>
          <TextField label="Priority" type="number" error={errors.priority?.message} {...register('priority')} />
          {existing && <SelectField label="Status" {...register('status')}><option value="ACTIVE">ACTIVE</option><option value="INACTIVE">INACTIVE</option></SelectField>}
        </div>
        <div>
          <label htmlFor="cond" className="mb-1 block text-sm font-medium text-slate-700">Condition (JSON)</label>
          <textarea id="cond" rows={6} className="w-full rounded-lg border border-slate-300 p-2 font-mono text-xs" {...register('condition')} />
          {errors.condition && <p role="alert" className="text-xs text-red-600">{errors.condition.message}</p>}
          <p className="mt-1 text-xs text-slate-500">Keys starting <code>subject.</code> choose who the policy applies to; other keys restrict the request. Scalar = equals, array = any of, {'{"gte":n}'} / {'{"ne":x}'} operators.</p>
        </div>
        <div className="flex justify-end gap-2"><Button variant="secondary" type="button" onClick={onClose}>Cancel</Button><Button type="submit" loading={m.isPending}>Save policy</Button></div>
      </form>
    </Modal>
  )
}

export default function PoliciesPage() {
  const policies = useQuery({ queryKey: ['policies'], queryFn: adminApi.policies })
  const [modal, setModal] = useState<{ existing?: PolicyView } | null>(null)
  return (
    <div className="space-y-4">
      <div className="flex items-center justify-between">
        <div><h1 className="text-2xl font-bold text-slate-900">Access policies</h1><p className="text-sm text-slate-500">Attribute-based rules that refine what a role may do.</p></div>
        <Button onClick={() => setModal({})}>New policy</Button>
      </div>
      <Card>
        {policies.error && <Alert>{toApiError(policies.error).message}</Alert>}
        <DataTable loading={policies.isLoading} rows={policies.data} rowKey={(p) => p.id} empty="No policies defined."
          columns={[
            { header: 'Policy', cell: (p) => <div><div className="font-mono text-xs">{p.code}</div><div className="text-xs text-slate-500">on {p.permissionCode}</div></div> },
            { header: 'Effect', cell: (p) => <Badge tone={p.effect === 'ALLOW' ? 'green' : 'red'}>{p.effect}</Badge> },
            { header: 'Condition', cell: (p) => <code className="block max-w-sm whitespace-pre-wrap break-all text-xs">{JSON.stringify(p.condition)}</code> },
            { header: 'Priority', cell: (p) => p.priority },
            { header: 'Status', cell: (p) => <Badge tone={p.status === 'ACTIVE' ? 'green' : 'slate'}>{p.status} v{p.version}</Badge> },
            { header: '', cell: (p) => <Button variant="ghost" onClick={() => setModal({ existing: p })}>Edit</Button> },
          ]} />
      </Card>
      {modal && <PolicyModal existing={modal.existing} onClose={() => setModal(null)} />}
    </div>
  )
}