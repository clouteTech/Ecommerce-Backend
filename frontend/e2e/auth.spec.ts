import { test, expect } from '@playwright/test'
import { env, mfaSignIn, otpFromMailpit, signIn } from './helpers'

test('customer: register -> OTP in Mailpit -> login -> dashboard -> reload keeps session -> logout', async ({ page }) => {
  const n = Date.now().toString().slice(-8)
  const email = `e2e${n}@mail.example`
  await page.goto('/register')
  await page.getByLabel('Full name').fill('E2E Customer')
  await page.getByLabel('Username').fill(`e2e${n}`)
  await page.getByLabel('Email').fill(email)
  await page.getByLabel('Password', { exact: true }).fill('Str0ngPass1')
  await page.getByLabel('Confirm password').fill('Str0ngPass1')
  await page.getByRole('button', { name: 'Create account' }).click()

  await expect(page.getByRole('heading', { name: 'Verify your email' })).toBeVisible()
  await page.getByLabel('Verification code').fill('000000')
  await page.getByRole('button', { name: 'Verify email' }).click()
  await expect(page.getByRole('alert')).toContainText('Incorrect code')
  await page.getByLabel('Verification code').fill(await otpFromMailpit(email))
  await page.getByRole('button', { name: 'Verify email' }).click()

  await expect(page.getByText('Email verified. You can sign in now.')).toBeVisible()
  await page.getByLabel('Email or username').fill(email)
  await page.getByLabel('Password').fill('Str0ngPass1')
  await page.getByRole('button', { name: 'Sign in' }).click()

  await expect(page).toHaveURL(/\/customer$/)
  await expect(page.getByRole('heading', { name: 'Customer dashboard' })).toBeVisible()
  await expect(page.getByRole('main').getByText(email)).toBeVisible()

  // Page reload loses the in-memory token: the HttpOnly refresh cookie must restore the session.
  await page.reload()
  await expect(page.getByRole('heading', { name: 'Customer dashboard' })).toBeVisible()
  expect(await page.evaluate(() => JSON.stringify({ ...localStorage, ...sessionStorage }))).not.toMatch(/token/i)
  const cookie = (await page.context().cookies()).find((c) => c.name === 'refresh_token')
  expect(cookie?.httpOnly).toBe(true)

  await page.getByRole('link', { name: 'Account security' }).click()
  await expect(page.getByRole('heading', { name: 'Account security' })).toBeVisible()
  await expect(page.getByText(/Session [0-9a-f]{8}/).first()).toBeVisible()

  await page.getByRole('button', { name: 'Sign out', exact: true }).click()
  await expect(page).toHaveURL(/\/login$/)
  await page.goto('/customer')
  await expect(page).toHaveURL(/\/login$/) // protected again after logout
})

test('role guard: a customer cannot open the admin portal', async ({ page }) => {
  await signIn(page, 'rahul_k', env.SEED_PASSWORD)
  await expect(page).toHaveURL(/\/customer$/)
  await page.goto('/admin')
  await expect(page.getByRole('heading', { name: 'Access denied' })).toBeVisible()
})

test('seller sample account lands on the seller dashboard', async ({ page }) => {
  await signIn(page, 'abc_electronics', env.SEED_PASSWORD)
  await expect(page.getByRole('heading', { name: 'Seller dashboard' })).toBeVisible()
})

test('invalid credentials show an error; repeated failures lock the account', async ({ page }) => {
  const n = Date.now().toString().slice(-8)
  // dedicated throw-away account so the shared sample accounts are never locked
  const email = `lock${n}@mail.example`
  const res = await fetch('http://localhost:8090/api/auth/register', { method: 'POST', headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ username: `lock${n}`, email, password: 'Str0ngPass1', userType: 'CUSTOMER', fullName: 'Lock Me' }) })
  const { challengeId } = await res.json() as { challengeId: string }
  await fetch('http://localhost:8090/api/auth/verify-otp', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ challengeId, otp: await otpFromMailpit(email) }) })

  await signIn(page, email, 'WrongPass1')
  await expect(page.getByRole('alert')).toContainText('Invalid credentials')
  for (let i = 0; i < 5; i++) { await page.getByLabel('Password').fill('WrongPass1'); await page.getByRole('button', { name: 'Sign in' }).click(); await page.waitForTimeout(300) }
  await page.getByLabel('Password').fill('Str0ngPass1')
  await page.getByRole('button', { name: 'Sign in' }).click()
  await expect(page.getByRole('alert')).toContainText('temporarily locked')
})

for (const [account, heading] of [['superadmin', 'Super Admin dashboard'], ['admin01', 'Admin dashboard']] as const) {
  test(`${account}: wrong TOTP is refused, correct TOTP signs in`, async ({ page }) => {
    await signIn(page, account, env.SEED_PASSWORD)
    await expect(page.getByRole('heading', { name: 'Two-step verification' })).toBeVisible()
    await page.getByLabel('Authentication code').fill('000000')
    await page.getByRole('button', { name: 'Verify and sign in' }).click()
    await expect(page.getByRole('alert')).toContainText('Invalid authentication code')
    await page.getByRole('button', { name: 'Back to sign in' }).click()
    await mfaSignIn(page, account, heading)
  })
}
test('forgot password flow resets the password via emailed OTP', async ({ page }) => {
  const n = Date.now().toString().slice(-8)
  const email = `reset${n}@mail.example`
  const res = await fetch('http://localhost:8090/api/auth/register', { method: 'POST', headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ username: `reset${n}`, email, password: 'Str0ngPass1', userType: 'CUSTOMER', fullName: 'Reset Me' }) })
  const { challengeId } = await res.json() as { challengeId: string }
  await fetch('http://localhost:8090/api/auth/verify-otp', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ challengeId, otp: await otpFromMailpit(email) }) })
  const seen = await otpFromMailpit(email)

  await page.goto('/forgot-password')
  await page.getByLabel('Email').fill(email)
  await page.getByRole('button', { name: 'Send reset code' }).click()
  await expect(page.getByRole('heading', { name: 'Reset password' })).toBeVisible()
  let code = seen
  for (let i = 0; i < 30 && code === seen; i++) { await page.waitForTimeout(500); code = await otpFromMailpit(email) }
  await page.getByLabel('Reset code').fill(code)
  await page.getByLabel('New password', { exact: true }).fill('N3wStrongPass')
  await page.getByLabel('Confirm new password').fill('N3wStrongPass')
  await page.getByRole('button', { name: 'Change password' }).click()
  await expect(page.getByText('Password changed. Sign in with your new password.')).toBeVisible()
  await page.getByLabel('Email or username').fill(email)
  await page.getByLabel('Password').fill('N3wStrongPass')
  await page.getByRole('button', { name: 'Sign in' }).click()
  await expect(page.getByRole('heading', { name: 'Customer dashboard' })).toBeVisible()
})