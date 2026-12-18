import { useState } from 'react'
import { useForm } from 'react-hook-form'
import { zodResolver } from '@hookform/resolvers/zod'
import { Link, Navigate, useLocation, useNavigate } from 'react-router-dom'
import AuthLayout from '../../layouts/AuthLayout'
import { Alert, Button, TextField } from '../../components/ui'
import { resetSchema } from '../../schemas/auth'
import { authApi } from '../../services/authApi'
import { toApiError } from '../../services/apiClient'

export default function ResetPasswordPage() {
  const { state } = useLocation() as { state?: { challengeId?: string; email?: string } }
  const navigate = useNavigate()
  const [error, setError] = useState<string | null>(null)
  const { register, handleSubmit, formState: { errors, isSubmitting } } =
    useForm<{ otp: string; newPassword: string; confirmPassword: string }>({ resolver: zodResolver(resetSchema) })

  if (!state?.challengeId) return <Navigate to="/forgot-password" replace />

  const onSubmit = handleSubmit(async (v) => {
    setError(null)
    try {
      await authApi.resetPassword(state.challengeId!, v.otp, v.newPassword)
      navigate('/login', { replace: true, state: { notice: 'Password changed. Sign in with your new password.' } })
    } catch (e) { setError(toApiError(e).message) }
  })

  return (
    <AuthLayout title="Reset password" subtitle={`Enter the code sent to ${state.email ?? 'your email'} and choose a new password.`}>
      <form onSubmit={onSubmit} className="space-y-4" noValidate>
        {error && <Alert>{error}</Alert>}
        <TextField label="Reset code" inputMode="numeric" maxLength={6} autoFocus error={errors.otp?.message} {...register('otp')} />
        <TextField label="New password" type="password" autoComplete="new-password" error={errors.newPassword?.message} {...register('newPassword')} />
        <TextField label="Confirm new password" type="password" autoComplete="new-password" error={errors.confirmPassword?.message} {...register('confirmPassword')} />
        <Button type="submit" className="w-full" loading={isSubmitting}>Change password</Button>
        <p className="text-center text-sm"><Link to="/login" className="text-indigo-600 hover:underline">Back to sign in</Link></p>
      </form>
    </AuthLayout>
  )
}