import { test, expect, type Page } from '@playwright/test'
import { env, mfaSignIn, signIn as rawSignIn } from './helpers'

const stamp = Date.now().toString().slice(-7)
test.describe.configure({ mode: 'serial' })   // one worker for the whole file, so `stamp` is the same in every test
async function signIn(page: Page, id: string) { await rawSignIn(page, id, env.SEED_PASSWORD); await expect(page).not.toHaveURL(/\/login/) }

test.describe('Guest cart and public content', () => {
  test('a visitor adds to a server-side cart, sees it, and it follows them into their account', async ({ page }) => {
    await page.goto('/shop?q=shirt')
    await page.getByRole('link', { name: 'Classic Cotton T-Shirt' }).click()
    await page.getByRole('button', { name: 'Add to cart' }).click()
    await expect(page).toHaveURL(/guest-cart/)
    await expect(page.getByText('Classic Cotton T-Shirt').first()).toBeVisible()
    await expect(page.getByTestId('guest-subtotal')).toContainText('₹')
    await expect(page.getByRole('link', { name: /^Cart, 1 items?/ })).toBeVisible()
    await page.getByRole('link', { name: 'Sign in to check out' }).click()
    await page.getByLabel('Email or username').fill('rahul_k'); await page.getByLabel('Password').fill(env.SEED_PASSWORD); await page.getByRole('button', { name: 'Sign in' }).click()
    await expect(page).not.toHaveURL(/\/login/)
    await page.goto('/cart')
    await expect(page.getByText('Classic Cotton T-Shirt').first()).toBeVisible()
    await expect(page.getByText('Items you chose earlier were added to your cart')).toBeVisible()
    await page.getByRole('button', { name: /^Remove Classic Cotton T-Shirt/ }).first().click()   // leave the cart as we found it
  })

  test('published pages are readable by anyone and linked from the footer; unknown pages are not found', async ({ page }) => {
    await page.goto('/')
    await page.getByRole('navigation', { name: 'Information' }).getByRole('link', { name: 'About us' }).click()
    await expect(page.getByRole('heading', { name: 'About us' })).toBeVisible()
    await page.goto('/pages/does-not-exist')
    await expect(page.getByText('This page is not available.')).toBeVisible()
  })

  test('review photos and votes: the buttons are shown to everyone, voting asks a guest to sign in', async ({ page }) => {
    await page.goto('/shop?q=shirt')
    await page.getByRole('link', { name: 'Classic Cotton T-Shirt' }).click()
    await expect(page.getByRole('heading', { name: 'Customer reviews' })).toBeVisible()
    await expect(page.getByLabel('Sort reviews')).toBeVisible()
    await expect(page.getByText('Was this helpful?').first()).toBeVisible()
    await expect(page.getByText('Sign in as a customer to vote').first()).toBeVisible()
  })
})

test.describe('Customer pages', () => {
  test('rewards, privacy and consents, and a support ticket from start to reply', async ({ page }) => {
    await signIn(page, 'rahul_k')
    await page.goto('/customer/loyalty')
    await expect(page.getByRole('heading', { name: 'Rewards' })).toBeVisible()
    await expect(page.getByTestId('points-balance')).toBeVisible()
    await expect(page.getByRole('button', { name: /^Redeem Rs 50 off|Need \d+ more/ }).first()).toBeVisible()

    await page.goto('/customer/consents')
    await expect(page.getByRole('heading', { name: 'Privacy and consents' })).toBeVisible()
    await expect(page.getByText('Terms and conditions').first()).toBeVisible()
    await expect(page.getByText('Offers and updates').first()).toBeVisible()

    await page.goto('/customer/support')
    await page.getByRole('button', { name: 'New ticket' }).click()
    await page.getByLabel('What is it about?').selectOption('ORDER')
    await page.getByLabel('Subject').fill(`Browser ticket ${stamp}`)
    await page.getByLabel('Message').fill('This ticket was raised from the browser test to check the whole flow.')
    await page.getByRole('button', { name: 'Send' }).click()
    await expect(page.getByText(/Ticket TKT-\d{8}-[0-9A-F]{6} created/)).toBeVisible()
    await page.getByRole('link', { name: /^TKT-/ }).first().click()
    await expect(page.getByRole('heading', { name: `Browser ticket ${stamp}` })).toBeVisible()
    await page.getByLabel('Your reply').fill('Adding a second message to the same conversation.')
    await page.getByRole('button', { name: 'Send reply' }).click()
    await expect(page.getByText('Adding a second message to the same conversation.')).toBeVisible()
  })
})

test.describe('Seller pages', () => {
  test('sales analytics and the support page open for a seller', async ({ page }) => {
    await signIn(page, 'abc_electronics')
    await page.goto('/seller/analytics')
    await expect(page.getByRole('heading', { name: 'Sales analytics' })).toBeVisible()
    await expect(page.getByText('Units sold')).toBeVisible()
    await page.goto('/seller/support')
    await expect(page.getByRole('heading', { name: 'Help and support' })).toBeVisible()
  })
})

test.describe('Staff pages', () => {
  test('super administrator: analytics, support queue, loyalty, content, tax rates and consent documents', async ({ page }) => {
    await mfaSignIn(page, 'superadmin', 'Super Admin dashboard')
    await page.goto('/super-admin/analytics')
    await expect(page.getByRole('heading', { name: 'Analytics' })).toBeVisible()
    await expect(page.getByText('Net revenue')).toBeVisible()
    await page.getByRole('button', { name: '7 days' }).click()
    await expect(page.getByText('Orders placed')).toBeVisible()

    await page.goto('/super-admin/support')
    await expect(page.getByRole('heading', { name: 'Support queue' })).toBeVisible()
    await page.getByLabel('Search').fill(stamp)
    await page.getByRole('row').filter({ hasText: `Browser ticket ${stamp}` }).getByRole('link', { name: /^TKT-/ }).click()
    await expect(page.getByRole('heading', { name: `Browser ticket ${stamp}` })).toBeVisible()
    await page.getByLabel('Reply').fill('Thanks for writing in, we are looking into it.')
    await page.getByRole('button', { name: 'Send reply' }).click()
    await expect(page.getByText('Thanks for writing in, we are looking into it.')).toBeVisible()
    await page.getByLabel('Priority').selectOption('HIGH')

    await page.goto('/super-admin/loyalty')
    await expect(page.getByRole('heading', { name: 'Loyalty programme' })).toBeVisible()
    await expect(page.getByText('Rs 50 off').first()).toBeVisible()

    await page.goto('/super-admin/content')
    await expect(page.getByRole('heading', { name: 'Storefront content' })).toBeVisible()
    await page.getByRole('button', { name: 'New page' }).click()
    await page.getByLabel('Address (letters, digits and -)').fill(`browser-${stamp}`)
    await page.getByLabel('Title').fill(`Browser page ${stamp}`)
    await page.getByLabel('Text (blank line starts a new paragraph)').fill('A page written from the browser test, saved as a draft first.')
    await page.getByRole('button', { name: 'Save' }).click()
    await expect(page.getByText(`Browser page ${stamp}`)).toBeVisible()
    await page.getByRole('row').filter({ hasText: `Browser page ${stamp}` }).getByRole('button', { name: 'Publish' }).click()
    await page.goto(`/pages/browser-${stamp}`)
    await expect(page.getByRole('heading', { name: `Browser page ${stamp}` })).toBeVisible()
    await page.goto('/super-admin/content')
    await page.getByRole('row').filter({ hasText: `Browser page ${stamp}` }).getByRole('button', { name: 'Archive' }).click()

    await page.goto('/super-admin/tax')
    await expect(page.getByRole('heading', { name: 'Tax rates' })).toBeVisible()
    await expect(page.getByRole('row').filter({ hasText: 'STANDARD' }).first()).toContainText('18.00%')
    await page.getByRole('button', { name: 'Calculate' }).click()
    await expect(page.getByTestId('tax-result')).toContainText('includes')

    await page.goto('/super-admin/consents')
    await expect(page.getByRole('heading', { name: 'Consent documents' })).toBeVisible()
    await expect(page.getByText('Privacy policy').first()).toBeVisible()
  })
})
