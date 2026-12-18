import { describe, it, expect } from 'vitest'
import { loginSchema, registerSchema, resetSchema, otpSchema } from '../schemas/auth'

const validReg = { fullName: 'Rahul Kumar', username: 'rahul_k', email: 'rahul@mail.example', userType: 'CUSTOMER', password: 'Str0ngPass1', confirmPassword: 'Str0ngPass1' }

describe('auth schemas', () => {
  it('requires login fields', () => {
    expect(loginSchema.safeParse({ identifier: '', password: '' }).success).toBe(false)
    expect(loginSchema.safeParse({ identifier: 'a@b.co', password: 'x' }).success).toBe(true)
  })
  it('accepts a valid registration', () => { expect(registerSchema.safeParse(validReg).success).toBe(true) })
  it.each([
    ['weak password', { password: 'weak', confirmPassword: 'weak' }],
    ['no digit', { password: 'NoDigitsHere', confirmPassword: 'NoDigitsHere' }],
    ['mismatch', { confirmPassword: 'Different1Pass' }],
    ['bad email', { email: 'nope' }],
    ['bad username', { username: 'a b' }],
    ['admin type', { userType: 'ADMIN' }],
  ])('rejects %s', (_n, patch) => { expect(registerSchema.safeParse({ ...validReg, ...patch }).success).toBe(false) })
  it('validates OTP is exactly 6 digits', () => {
    expect(otpSchema.safeParse({ otp: '123456' }).success).toBe(true)
    expect(otpSchema.safeParse({ otp: '12345' }).success).toBe(false)
    expect(otpSchema.safeParse({ otp: 'abcdef' }).success).toBe(false)
  })
  it('requires matching new passwords on reset', () => {
    expect(resetSchema.safeParse({ otp: '123456', newPassword: 'Str0ngPass1', confirmPassword: 'Str0ngPass2' }).success).toBe(false)
  })
})