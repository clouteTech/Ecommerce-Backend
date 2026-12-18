import { useEffect, useState } from 'react'
import { Link, useSearchParams } from 'react-router-dom'
import { useForm } from 'react-hook-form'
import { zodResolver } from '@hookform/resolvers/zod'
import { z } from 'zod'
import { useMutation, useQuery } from '@tanstack/react-query'
import QRCode from 'qrcode'
import AuthLayout from '../../layouts/AuthLayout'
import { adminMgmtApi } from '../../services/adminMgmtApi'
import { toApiError } from '../../services/apiClient'
import { Alert, Button, Spinner, TextField } from '../../components/ui'
import type { MfaSetup } from '../../types/admins'

const pwSchema = z.object({
  password: z.string().min(8, 'At least 8 characters').max(72).regex(/[a-z]/, 'Add a lowercase letter').regex(/[A-Z]/, 'Add an uppercase letter').regex(/\d/, 'Add a digit'),
  confirm: z.string(),
}).refine((v) => v.password === v.confirm, { path: ['confirm'], message: 'Passwords do not match' })
const codeSchema = z.object({ code: z.string().regex(/^[0-9]{6}$/, 'Enter the 6-digit code') })

function Qr({ uri }: { uri: string }) {
  const [src, setSrc] = useState('')
  useEffect(() => { QRCode.toDataURL(uri, { width: 180, margin: 1 }).then(setSrc).catch(() => setSrc('')) }, [uri])
  return src ? <img src={src} alt="Authenticator QR code" className="mx-auto h-44 w-44" /> : null
}

export default function AcceptInvitePage() {
  const [params] = useSearchParams(); const token = params.get('token') ?? ''
  const [setup, setSetup] = useState<MfaSetup | null>(null); const [done, setDone] = useState(false)
  const info = useQuery({ queryKey: ['invite', token], queryFn: () => adminMgmtApi.validateInvite(token), enabled: !!token, retry: false })
  const pw = useForm<z.infer<typeof pwSchema>>({ resolver: zodResolver(pwSchema) })
  const cd = useForm<z.infer<typeof codeSchema>>({ resolver: zodResolver(codeSchema) })
  const accept = useMutation({ mutationFn: (v: z.infer<typeof pwSchema>) => adminMgmtApi.acceptInvite(token, v.password), onSuccess: setSetup })
  const confirm = useMutation({ mutationFn: (v: z.infer<typeof codeSchema>) => adminMgmtApi.confirmInvite(token, v.code), onSuccess: () => setDone(true) })

  if (!token) return <AuthLayout title="Invitation"><Alert>This invitation link is incomplete. Open the link from your email.</Alert></AuthLayout>
  if (info.isLoading) return <AuthLayout title="Invitation"><Spinner /></AuthLayout>
  if (info.error) return <AuthLayout title="Invitation"><Alert>{toApiError(info.error).message}</Alert></AuthLayout>
  if (done) return (
    <AuthLayout title="You are all set" subtitle="Your administrator account is active.">
      <Alert kind="success">Password and authenticator app are configured.</Alert>
      <Link to="/login" className="mt-4 inline-block rounded-lg bg-indigo-600 px-4 py-2 text-sm font-medium text-white">Go to sign in</Link>
    </AuthLayout>)

  return (
    <AuthLayout title="Activate your administrator account" subtitle={`${info.data!.fullName} (${info.data!.adminCode}) · ${info.data!.email}`}>
      {!setup ? (
        <form onSubmit={pw.handleSubmit((v) => accept.mutate(v))} className="space-y-4" noValidate>
          {accept.error && <Alert>{toApiError(accept.error).message}</Alert>}
          <TextField label="New password" type="password" autoComplete="new-password" error={pw.formState.errors.password?.message} {...pw.register('password')} />
          <TextField label="Confirm password" type="password" autoComplete="new-password" error={pw.formState.errors.confirm?.message} {...pw.register('confirm')} />
          <Button type="submit" loading={accept.isPending} className="w-full">Continue</Button>
        </form>
      ) : (
        <form onSubmit={cd.handleSubmit((v) => confirm.mutate(v))} className="space-y-4" noValidate>
          <p className="text-sm text-slate-600">Scan this code with an authenticator app (Google Authenticator, Microsoft Authenticator, Authy), then enter the 6-digit code it shows.</p>
          <Qr uri={setup.otpauthUri} />
          <p className="text-center text-xs text-slate-500">Cannot scan? Enter this key manually:<br /><span className="select-all font-mono text-sm text-slate-800" data-testid="manual-key">{setup.secret}</span></p>
          {confirm.error && <Alert>{toApiError(confirm.error).message}</Alert>}
          <TextField label="Authentication code" inputMode="numeric" autoComplete="one-time-code" maxLength={6} error={cd.formState.errors.code?.message} {...cd.register('code')} />
          <Button type="submit" loading={confirm.isPending} className="w-full">Activate account</Button>
        </form>
      )}
    </AuthLayout>
  )
}