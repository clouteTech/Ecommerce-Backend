import { useState } from 'react'
import { useForm } from 'react-hook-form'
import { zodResolver } from '@hookform/resolvers/zod'
import { Link, useNavigate } from 'react-router-dom'
import AuthLayout from '../../layouts/AuthLayout'
import { Alert, Button, SelectField, TextField } from '../../components/ui'
import { registerSchema, type RegisterForm } from '../../schemas/auth'
import { authApi } from '../../services/authApi'
import { toApiError } from '../../services/apiClient'

export default function RegisterPage() {
  const navigate = useNavigate()
  const [error, setError] = useState<string | null>(null)
  const { register, handleSubmit, setError: setFieldError, formState: { errors, isSubmitting } } =
    useForm<RegisterForm>({ resolver: zodResolver(registerSchema), defaultValues: { userType: 'CUSTOMER' } })

  const onSubmit = handleSubmit(async (v) => {
    setError(null)
    try {
      const c = await authApi.register({ username: v.username, email: v.email, phone: v.phone || undefined, password: v.password, userType: v.userType, fullName: v.fullName })
      navigate('/verify-otp', { state: { challengeId: c.challengeId, email: v.email } })
    } catch (e) {
      const err = toApiError(e)
      if (err.fieldErrors) Object.entries(err.fieldErrors).forEach(([k, m]) => setFieldError(k as keyof RegisterForm, { message: m }))
      setError(err.message)
    }
  })

  return (
    <AuthLayout title="Create your account" subtitle="Shop as a customer or sell on MarketHub.">
      <form onSubmit={onSubmit} className="space-y-4" noValidate>
        {error && <Alert>{error}</Alert>}
        <SelectField label="I want to" error={errors.userType?.message} {...register('userType')}>
          <option value="CUSTOMER">Shop (customer)</option>
          <option value="SELLER">Sell products (seller)</option>
        </SelectField>
        <TextField label="Full name" autoComplete="name" error={errors.fullName?.message} {...register('fullName')} />
        <TextField label="Username" autoComplete="username" error={errors.username?.message} {...register('username')} />
        <TextField label="Email" type="email" autoComplete="email" error={errors.email?.message} {...register('email')} />
        <TextField label="Phone (optional)" type="tel" autoComplete="tel" placeholder="+919800000000" error={errors.phone?.message} {...register('phone', { setValueAs: (v) => (v === '' ? undefined : v) })} />
        <TextField label="Password" type="password" autoComplete="new-password" hint="8+ characters with upper, lower case and a digit" error={errors.password?.message} {...register('password')} />
        <TextField label="Confirm password" type="password" autoComplete="new-password" error={errors.confirmPassword?.message} {...register('confirmPassword')} />
        <Button type="submit" className="w-full" loading={isSubmitting}>Create account</Button>
        <p className="text-center text-sm text-slate-600">Already registered? <Link to="/login" className="text-indigo-600 hover:underline">Sign in</Link></p>
      </form>
    </AuthLayout>
  )
}