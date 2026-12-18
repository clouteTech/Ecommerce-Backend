import { useState } from 'react'
import { useForm } from 'react-hook-form'
import { zodResolver } from '@hookform/resolvers/zod'
import { Link, useNavigate } from 'react-router-dom'
import AuthLayout from '../../layouts/AuthLayout'
import { Alert, Button, TextField } from '../../components/ui'
import { forgotSchema } from '../../schemas/auth'
import { authApi } from '../../services/authApi'
import { toApiError } from '../../services/apiClient'

export default function ForgotPasswordPage() {
  const navigate = useNavigate()
  const [error, setError] = useState<string | null>(null)
  const { register, handleSubmit, formState: { errors, isSubmitting } } = useForm<{ email: string }>({ resolver: zodResolver(forgotSchema) })

  const onSubmit = handleSubmit(async (v) => {
    setError(null)
    try {
      const c = await authApi.forgotPassword(v.email)
      navigate('/reset-password', { state: { challengeId: c.challengeId, email: v.email } })
    } catch (e) { setError(toApiError(e).message) }
  })

  return (
    <AuthLayout title="Forgot password" subtitle="Enter your email and we will send a reset code if the account exists.">
      <form onSubmit={onSubmit} className="space-y-4" noValidate>
        {error && <Alert>{error}</Alert>}
        <TextField label="Email" type="email" autoComplete="email" autoFocus error={errors.email?.message} {...register('email')} />
        <Button type="submit" className="w-full" loading={isSubmitting}>Send reset code</Button>
        <p className="text-center text-sm"><Link to="/login" className="text-indigo-600 hover:underline">Back to sign in</Link></p>
      </form>
    </AuthLayout>
  )
}