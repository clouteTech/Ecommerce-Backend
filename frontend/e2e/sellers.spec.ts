import { test, expect, type Page } from '@playwright/test'
import { API, mfaSignIn, otpFromMailpit, signIn } from './helpers'

const stamp = Date.now().toString().slice(-7)
const username = `e2eseller${stamp}`
const email = `${username}@mail.example`
const password = 'Str0ngPass1'
const business = `E2E Traders ${stamp}`
const pdf = (text: string) => Buffer.from(`%PDF-1.4\n1 0 obj<</Type/Catalog>>endobj\n% ${text}\ntrailer<</Root 1 0 R>>\n%%EOF\n`)

async function registerSeller() {
  const r = await fetch(`${API}/api/auth/register`, { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ username, email, password, userType: 'SELLER', fullName: 'E2E Seller' }) })
  const { challengeId } = await r.json() as { challengeId: string }
  const v = await fetch(`${API}/api/auth/verify-otp`, { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ challengeId, otp: await otpFromMailpit(email) }) })
  if (v.status !== 204) throw new Error('verify failed ' + v.status)
}

const upload = (page: Page, label: string, name: string, body: Buffer, mime = 'application/pdf') =>
  page.getByLabel(`${label} file`, { exact: true }).setInputFiles({ name, mimeType: mime, buffer: body })

test.describe.serial('Seller onboarding and KYC review', () => {
  let seller: Page
  let admin: Page

  test.beforeAll(async ({ browser }) => {
    await registerSeller()
    seller = await (await browser.newContext()).newPage()
    admin = await (await browser.newContext()).newPage()
  })
  test.afterAll(async () => { await seller.context().close(); await admin.context().close() })

  test('seller signs in, sees onboarding prompt and creates the profile', async () => {
    await signIn(seller, username, password)
    await expect(seller.getByRole('heading', { name: 'Seller dashboard' })).toBeVisible()
    await expect(seller.getByText('Create your seller profile to start selling')).toBeVisible()
    await seller.getByRole('navigation', { name: 'Main' }).getByRole('link', { name: 'Profile & KYC' }).click()
    await seller.getByRole('button', { name: 'Create profile' }).click()
    await expect(seller.getByText('Enter your business name')).toBeVisible()
    await seller.getByLabel('Business name').fill(business)
    await seller.getByRole('button', { name: 'Create profile' }).click()
    await expect(seller.getByRole('heading', { name: new RegExp(business) })).toBeVisible()
    await expect(seller.getByText('DRAFT', { exact: true }).first()).toBeVisible()
    await expect(seller.getByRole('button', { name: 'Submit for review' })).toBeDisabled()
  })

  test('documents: wrong type refused locally, valid files uploaded, bank validated and saved', async () => {
    await upload(seller, 'PAN card', 'notes.txt', Buffer.from('plain text'), 'text/plain')
    await expect(seller.getByText('Only PDF, PNG or JPEG files are accepted')).toBeVisible()
    await upload(seller, 'PAN card', 'pan.pdf', pdf('pan v1'))
    await expect(seller.getByText('PAN card uploaded')).toBeVisible()
    await upload(seller, 'GST certificate', 'gst.pdf', pdf('gst'))
    await upload(seller, 'Business address proof', 'addr.pdf', pdf('address'))
    await expect(seller.getByText('addr.pdf')).toBeVisible()
    await seller.getByLabel('Bank name').fill('State Bank')
    await seller.getByLabel('IFSC').fill('BAD')
    await seller.getByLabel('Account number').fill('12')
    await seller.getByRole('button', { name: 'Save bank account' }).click()
    await expect(seller.getByText(/Invalid IFSC/)).toBeVisible()
    await expect(seller.getByText('9 to 18 digits')).toBeVisible()
    await seller.getByLabel('IFSC').fill('SBIN0001234')
    await seller.getByLabel('Account number').fill('998877665544')
    await seller.getByRole('button', { name: 'Save bank account' }).click()
    await expect(seller.getByText('Bank account saved')).toBeVisible()
    await expect(seller.getByText(/XXXXXX5544/)).toBeVisible()
    await expect(seller.getByText('998877665544')).toHaveCount(0)
    await expect(seller.getByRole('button', { name: 'Submit for review' })).toBeEnabled()
    await seller.getByRole('button', { name: 'Submit for review' }).click()
    await expect(seller.getByText('Submitted for review', { exact: true })).toBeVisible()
    await expect(seller.getByText(/documents are being reviewed/)).toBeVisible()
    await expect(seller.getByRole('button', { name: 'Replace' })).toHaveCount(0)
  })

  test('admin finds the submission, opens a document and asks for a new PAN', async () => {
    await mfaSignIn(admin, 'admin01', 'Admin dashboard')
    await expect(admin.getByText('Seller KYC queue')).toBeVisible()
    await admin.getByRole('navigation', { name: 'Main' }).getByRole('link', { name: 'Sellers' }).click()
    await admin.getByLabel('Search').fill(business)
    await admin.getByRole('row').filter({ hasText: business }).getByRole('button', { name: 'Review' }).click()
    await expect(admin.getByRole('heading', { name: new RegExp(business) })).toBeVisible()
    await expect(admin.getByText(email)).toBeVisible()
    await expect(admin.getByText('XXXXXX5544')).toBeVisible()
    const [popup, res] = await Promise.all([admin.waitForEvent('popup'), admin.waitForResponse((r) => r.url().includes('/documents/') && r.url().endsWith('/file')), admin.getByRole('button', { name: 'Open document' }).first().click()])
    expect(res.status()).toBe(200)
    expect(res.headers()['content-type']).toContain('application/pdf')
    await popup.close()
    await admin.getByRole('button', { name: 'Request changes' }).click()
    const dlg = admin.getByRole('dialog')
    await expect(dlg.getByRole('button', { name: 'Request changes' })).toBeDisabled()
    await dlg.getByLabel('PAN').check()
    await dlg.getByLabel(/Reason/).fill('PAN scan is unreadable')
    await dlg.getByRole('button', { name: 'Request changes' }).click()
    await expect(admin.getByText(/is now RESUBMIT_REQUIRED/)).toBeVisible()
  })

  test('seller replaces the PAN, resubmits; admin approves', async () => {
    await seller.reload()
    await expect(seller.getByText(/PAN scan is unreadable/).first()).toBeVisible()
    await expect(seller.getByRole('button', { name: 'Submit for review' })).toBeDisabled()
    await upload(seller, 'PAN card', 'pan2.pdf', pdf('pan v2'))
    await expect(seller.getByText('pan2.pdf')).toBeVisible()
    await seller.getByRole('button', { name: 'Submit for review' }).click()
    await expect(seller.getByText('Submitted for review', { exact: true })).toBeVisible()
    await admin.reload()
    await admin.getByRole('button', { name: 'Approve' }).click()
    await admin.getByRole('dialog').getByRole('button', { name: 'Approve seller' }).click()
    await expect(admin.getByText(/is now APPROVED/).first()).toBeVisible()
    await seller.reload()
    await expect(seller.getByText('Your seller account is approved.')).toBeVisible()
    await expect(seller.getByRole('button', { name: 'Replace' })).toHaveCount(0)
  })

  test('admin suspends and reactivates the approved seller', async () => {
    await admin.getByRole('button', { name: 'Suspend seller' }).click()
    const dlg = admin.getByRole('dialog')
    await dlg.getByLabel(/Reason/).fill('E2E compliance check')
    await dlg.getByRole('button', { name: 'Suspend seller' }).click()
    await expect(admin.getByText(/is now SUSPENDED/).first()).toBeVisible()
    await admin.getByRole('button', { name: 'Reactivate seller' }).click()
    await admin.getByRole('dialog').getByLabel(/Reason/).fill('Check passed')
    await admin.getByRole('dialog').getByRole('button', { name: 'Reactivate seller' }).click()
    await expect(admin.getByText(/is now APPROVED/).first()).toBeVisible()
  })

  test('a seller cannot open the admin seller review pages', async () => {
    await seller.goto('/admin/sellers')
    await expect(seller).toHaveURL(/unauthorized|\/seller/)
  })
})