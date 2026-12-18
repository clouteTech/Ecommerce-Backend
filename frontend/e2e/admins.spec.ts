import { test, expect, type Page } from '@playwright/test'
import { env, mfaSignIn, signIn, totp } from './helpers'

const stamp = Date.now().toString().slice(-6)
const username = `e2eadm${stamp}`
const email = `${username}@mail.example`
const adminPw = 'Adm1nStrong!'
const fullName = `E2E Admin ${stamp}`

async function inviteToken(to: string): Promise<string> {
  for (let i = 0; i < 40; i++) {
    const list = await (await fetch('http://localhost:8025/api/v1/messages?limit=50')).json() as { messages: { ID: string; Subject: string; To: { Address: string }[] }[] }
    for (const m of list.messages.filter((x) => x.To[0].Address === to && /invited/i.test(x.Subject))) {
      const full = await (await fetch(`http://localhost:8025/api/v1/message/${m.ID}`)).json() as { Text: string }
      const t = full.Text.match(/accept-invite\?token=([A-Za-z0-9_-]+)/)
      if (t) return t[1]
    }
    await new Promise((r) => setTimeout(r, 500))
  }
  throw new Error('invitation mail not found')
}

async function signInWithSecret(page: Page, id: string, pw: string, secret: string, heading: string) {
  for (let attempt = 0; attempt < 3; attempt++) {
    await signIn(page, id, pw)
    await expect(page.getByRole('heading', { name: 'Two-step verification' })).toBeVisible()
    for (const offset of [0, 1]) {
      await page.getByLabel('Authentication code').fill(totp(secret, offset))
      await page.getByRole('button', { name: 'Verify and sign in' }).click()
      const ok = page.getByRole('heading', { name: heading }); const bad = page.getByRole('alert')
      await Promise.race([ok.waitFor({ timeout: 8000 }), bad.waitFor({ timeout: 8000 })]).catch(() => {})
      if (await ok.isVisible()) return
    }
    await page.waitForTimeout(31_000)
  }
  throw new Error('MFA sign-in failed')
}

test.describe.serial('Admin management', () => {
  let sup: Page
  let secret = ''

  test.beforeAll(async ({ browser }) => {
    sup = await (await browser.newContext()).newPage()
    await mfaSignIn(sup, 'superadmin', 'Super Admin dashboard')
  })
  test.afterAll(async () => { await sup.context().close() })

  test('Super Admin dashboard shows live admin statistics', async () => {
    await expect(sup.getByText('Active admins')).toBeVisible()
    await expect(sup.getByText('Open invitations')).toBeVisible()
    await expect(sup.getByText('Recent admin activity')).toBeVisible()
  })

  test('admins list shows the seeded admins and filters', async () => {
    await sup.getByRole('navigation', { name: 'Main' }).getByRole('link', { name: 'Admins' }).click()
    await expect(sup.getByRole('heading', { name: 'Admins' })).toBeVisible()
    // the list is paged and earlier runs add admins, so find the seeded ones through the search box
    await sup.getByLabel('Search').fill('SUPER001')
    await expect(sup.getByRole('row').filter({ hasText: 'SUPER001' })).toBeVisible()
    await sup.getByLabel('Search').fill('ADMIN001')
    await expect(sup.getByRole('row').filter({ hasText: 'ADMIN001' })).toBeVisible()
    await sup.getByLabel('Search').fill('arjun')
    await expect(sup.getByRole('row').filter({ hasText: 'SUPER001' })).toHaveCount(0)
    await sup.getByLabel('Search').fill('')
  })

  test('invite form validates, then sends the invitation', async () => {
    await sup.getByRole('button', { name: 'Invite admin' }).click()
    await sup.getByRole('button', { name: 'Send invitation' }).click()
    await expect(sup.getByText('Enter the full name')).toBeVisible()
    await sup.getByLabel('Full name').fill(fullName)
    await sup.getByLabel('Username').fill(username)
    await sup.getByLabel('Email').fill(email)
    await sup.getByRole('button', { name: 'Send invitation' }).click()
    await expect(sup.getByText(/ADMIN\d+ created and invitation emailed/)).toBeVisible()
    await expect(sup.getByRole('row').filter({ hasText: fullName }).getByText('INVITED')).toBeVisible()
  })

  test('invited admin sets a password and enrols TOTP from the emailed link', async ({ browser }) => {
    const token = await inviteToken(email)
    const p = await (await browser.newContext()).newPage()
    await p.goto(`/accept-invite?token=${token}`)
    await expect(p.getByText(email)).toBeVisible()
    await p.getByLabel('New password', { exact: true }).fill('weak')
    await p.getByLabel('Confirm password').fill('weak')
    await p.getByRole('button', { name: 'Continue' }).click()
    await expect(p.getByText('At least 8 characters')).toBeVisible()
    await p.getByLabel('New password', { exact: true }).fill(adminPw)
    await p.getByLabel('Confirm password').fill(adminPw)
    await p.getByRole('button', { name: 'Continue' }).click()
    await expect(p.getByAltText('Authenticator QR code')).toBeVisible()
    secret = (await p.getByTestId('manual-key').innerText()).trim()
    expect(secret).toMatch(/^[A-Z2-7]{16,}$/)
    await p.getByLabel('Authentication code').fill('000000')
    await p.getByRole('button', { name: 'Activate account' }).click()
    await expect(p.getByRole('alert')).toBeVisible()
    await p.getByLabel('Authentication code').fill(totp(secret))
    await p.getByRole('button', { name: 'Activate account' }).click()
    await expect(p.getByText('You are all set')).toBeVisible()
    await p.goto(`/accept-invite?token=${token}`)
    await expect(p.getByRole('alert')).toContainText('no longer active')
    await p.context().close()
  })

  test('new admin signs in with TOTP and sees the Admin dashboard', async ({ browser }) => {
    const p = await (await browser.newContext()).newPage()
    await signInWithSecret(p, username, adminPw, secret, 'Admin dashboard')
    await expect(p.getByText('My responsibilities')).toBeVisible()
    await expect(p.getByRole('navigation', { name: 'Main' }).getByRole('link', { name: 'Admins' })).toHaveCount(0)
    await p.goto('/super-admin/admins')
    await expect(p).toHaveURL(/unauthorized|\/admin/)
    await p.context().close()
  })

  test('Super Admin opens details, assigns a scope, suspends and reactivates', async () => {
    await sup.getByLabel('Search').fill(fullName)
    await sup.getByRole('row').filter({ hasText: fullName }).getByRole('button', { name: 'View' }).click()
    await expect(sup.getByRole('heading', { name: new RegExp(fullName) })).toBeVisible()
    await expect(sup.getByText(email)).toBeVisible()
    const scope = '11111111-2222-3333-4444-555555555555'
    await sup.getByLabel('Scope id (UUID)').fill('not-a-uuid')
    await expect(sup.getByText('Enter a valid UUID')).toBeVisible()
    await sup.getByLabel('Scope id (UUID)').fill(scope)
    await sup.getByRole('button', { name: 'Assign' }).click()
    await expect(sup.getByText('Scope assigned')).toBeVisible()
    await expect(sup.getByText(scope)).toBeVisible()
    await sup.getByRole('button', { name: 'Suspend' }).click()
    await sup.getByLabel('Reason (kept in the history)').fill('E2E policy check')
    await sup.getByRole('dialog').getByRole('button', { name: 'Suspend' }).click()
    await expect(sup.getByText('is now SUSPENDED')).toBeVisible()
    await expect(sup.getByText('E2E policy check')).toBeVisible()
    await sup.getByRole('button', { name: 'Reactivate' }).click()
    await sup.getByLabel('Reason (kept in the history)').fill('E2E review complete')
    await sup.getByRole('dialog').getByRole('button', { name: 'Reactivate' }).click()
    await expect(sup.getByText('is now ACTIVE')).toBeVisible()
  })
})