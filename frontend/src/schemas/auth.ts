import { z } from 'zod'

const password = z.string().min(8, 'At least 8 characters').max(72)
  .regex(/[a-z]/, 'Needs a lower-case letter').regex(/[A-Z]/, 'Needs an upper-case letter').regex(/\d/, 'Needs a digit')
const otp = z.string().regex(/^\d{6}$/, 'Enter the 6-digit code')

export const loginSchema = z.object({
  identifier: z.string().trim().min(1, 'Enter your email or username'),
  password: z.string().min(1, 'Enter your password'),
})
export const mfaSchema = z.object({ code: otp })

export const registerSchema = z.object({
  fullName: z.string().trim().min(2, 'Enter your full name').max(120),
  username: z.string().trim().min(3, 'At least 3 characters').max(100).regex(/^[A-Za-z0-9_.-]+$/, 'Letters, digits, _ . - only'),
  email: z.string().trim().email('Enter a valid email').max(255),
  phone: z.string().trim().regex(/^(\+?\d{10,15})?$/, '10-15 digits').optional(),
  userType: z.enum(['CUSTOMER', 'SELLER']),
  password,
  confirmPassword: z.string(),
}).refine((v) => v.password === v.confirmPassword, { path: ['confirmPassword'], message: 'Passwords do not match' })

export const otpSchema = z.object({ otp })
export const forgotSchema = z.object({ email: z.string().trim().email('Enter a valid email') })
export const resetSchema = z.object({
  otp, newPassword: password, confirmPassword: z.string(),
}).refine((v) => v.newPassword === v.confirmPassword, { path: ['confirmPassword'], message: 'Passwords do not match' })

export type LoginForm = z.infer<typeof loginSchema>
export type RegisterForm = z.infer<typeof registerSchema>