import { useState } from 'react'
import { useForm } from 'react-hook-form'
import { zodResolver } from '@hookform/resolvers/zod'
import { Link, Navigate, useLocation, useNavigate } from 'react-router-dom'
import AuthLayout from '../../layouts/AuthLayout'
import { Alert, Button, TextField } from '../../components/ui'
import { loginSchema, mfaSchema, type LoginForm } from '../../schemas/auth'
import { authApi } from '../../services/authApi'
import { setAccessToken, toApiError } from '../../services/apiClient'
import { useAppDispatch, useAppSelector } from '../../store'
import { setSession } from '../../store/authSlice'
import { homeFor } from '../../utils/roles'
import type { AuthResponse } from '../../types/auth'

export default function LoginPage() {
  const dispatch = useAppDispatch()
  const navigate = useNavigate()
  const location = useLocation() as { state?: { from?: string; notice?: string } }
  const user = useAppSelector((s) => s.auth.user)
  const [error, setError] = useState<string | null>(null)
  const [challengeId, setChallengeId] = useState<string | null>(null)

  const form = useForm<LoginForm>({ resolver: zodResolver(loginSchema) })
  const mfa = useForm<{ code: string }>({ resolver: zodResolver(mfaSchema) })

  if (user) return <Navigate to={homeFor(user.userType)} replace />

  function finish(r: AuthResponse) {
    if (r.mfaRequired && r.challengeId) { setChallengeId(r.challengeId); return }
    if (r.accessToken && r.user) {
      setAccessToken(r.accessToken)
      dispatch(setSession(r.user))
      navigate(location.state?.from && location.state.from !== '/login' ? location.state.from : homeFor(r.user.userType), { replace: true })
    }
  }

  const onLogin = form.handleSubmit(async (v) => {
    setError(null)
    try { finish(await authApi.login(v.identifier, v.password)) } catch (e) { setError(toApiError(e).message) }
  })
  const onMfa = mfa.handleSubmit(async (v) => {
    setError(null)
    try { finish(await authApi.verifyMfa(challengeId!, v.code)) } catch (e) {
      const err = toApiError(e)
      setError(err.message)
      if (err.code === 'CHALLENGE_INVALID' || err.code === 'MFA_ATTEMPTS' || err.code === 'CHALLENGE_NOT_FOUND') setChallengeId(null)
    }
  })

  if (challengeId) {
    return (
      <AuthLayout title="Two-step verification" subtitle="Enter the 6-digit code from your authenticator app.">
        <form onSubmit={onMfa} className="space-y-4" noValidate>
          {error && <Alert>{error}</Alert>}
          <TextField label="Authentication code" inputMode="numeric" autoComplete="one-time-code" maxLength={6} autoFocus
            error={mfa.formState.errors.code?.message} {...mfa.register('code')} />
          <Button type="submit" className="w-full" loading={mfa.formState.isSubmitting}>Verify and sign in</Button>
          <button type="button" className="w-full text-sm text-slate-500 hover:underline" onClick={() => { setChallengeId(null); setError(null) }}>Back to sign in</button>
        </form>
      </AuthLayout>
    )
  }

  return (
    <AuthLayout title="Sign in" subtitle="Welcome back to MarketHub.">
      <form onSubmit={onLogin} className="space-y-4" noValidate>
        {location.state?.notice && <Alert kind="success">{location.state.notice}</Alert>}
        {error && <Alert>{error}</Alert>}
        <TextField label="Email or username" autoComplete="username" autoFocus error={form.formState.errors.identifier?.message} {...form.register('identifier')} />
        <TextField label="Password" type="password" autoComplete="current-password" error={form.formState.errors.password?.message} {...form.register('password')} />
        <Button type="submit" className="w-full" loading={form.formState.isSubmitting}>Sign in</Button>
        <div className="flex justify-between text-sm">
          <Link to="/forgot-password" className="text-indigo-600 hover:underline">Forgot password?</Link>
          <Link to="/register" className="text-indigo-600 hover:underline">Create account</Link>
        </div>
      </form>
    </AuthLayout>
  )
}