import { useState } from 'react'
import { useForm } from 'react-hook-form'
import { zodResolver } from '@hookform/resolvers/zod'
import { Link, Navigate, useLocation, useNavigate } from 'react-router-dom'
import AuthLayout from '../../layouts/AuthLayout'
import { Alert, Button, TextField } from '../../components/ui'
import { otpSchema } from '../../schemas/auth'
import { authApi } from '../../services/authApi'
import { toApiError } from '../../services/apiClient'

export default function VerifyOtpPage() {
  const { state } = useLocation() as { state?: { challengeId?: string; email?: string } }
  const navigate = useNavigate()
  const [error, setError] = useState<string | null>(null)
  const { register, handleSubmit, formState: { errors, isSubmitting } } = useForm<{ otp: string }>({ resolver: zodResolver(otpSchema) })

  if (!state?.challengeId) return <Navigate to="/register" replace />

  const onSubmit = handleSubmit(async (v) => {
    setError(null)
    try {
      await authApi.verifyOtp(state.challengeId!, v.otp)
      navigate('/login', { replace: true, state: { notice: 'Email verified. You can sign in now.' } })
    } catch (e) { setError(toApiError(e).message) }
  })

  return (
    <AuthLayout title="Verify your email" subtitle={`We sent a 6-digit code to ${state.email ?? 'your email'}. It expires in 10 minutes.`}>
      <form onSubmit={onSubmit} className="space-y-4" noValidate>
        {error && <Alert>{error}</Alert>}
        <TextField label="Verification code" inputMode="numeric" autoComplete="one-time-code" maxLength={6} autoFocus error={errors.otp?.message} {...register('otp')} />
        <Button type="submit" className="w-full" loading={isSubmitting}>Verify email</Button>
        <p className="text-center text-sm text-slate-600">Wrong email? <Link to="/register" className="text-indigo-600 hover:underline">Start again</Link></p>
      </form>
    </AuthLayout>
  )
}