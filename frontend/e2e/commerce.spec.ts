import { test, expect } from '@playwright/test'
import { env, mfaSignIn, signIn as rawSignIn } from './helpers'
import type { Page } from '@playwright/test'

// sign in and wait until the app has left the login page (otherwise the next goto() cancels the sign-in)
async function signIn(page: Page, id: string, pw: string) { await rawSignIn(page, id, pw); await expect(page).not.toHaveURL(/\/login/) }

test.describe('Customer shopping flow', () => {
  test('guest is sent to sign in; customer adds to cart, checks out and pays with the simulator', async ({ page }) => {
    // a guest cannot use the cart
    await page.goto('/cart')
    await expect(page).toHaveURL(/login/)

    await signIn(page, 'rahul_k', env.SEED_PASSWORD)
    await page.goto('/shop?q=shirt')
    await expect(page.getByRole('link', { name: /^Cart, \d+ items?/ })).toBeVisible()
    await page.getByRole('link', { name: 'Classic Cotton T-Shirt' }).click()
    await expect(page.getByRole('heading', { name: 'Classic Cotton T-Shirt' })).toBeVisible()
    await page.getByRole('button', { name: 'Add to cart' }).click()

    await page.goto('/cart')
    await expect(page.getByRole('heading', { name: /cart/i }).first()).toBeVisible()
    await expect(page.getByText('Classic Cotton T-Shirt').first()).toBeVisible()
    await expect(page.getByTestId('cart-total')).toContainText('₹')
    await page.getByRole('button', { name: 'Proceed to checkout' }).click()

    await expect(page).toHaveURL(/checkout/)
    await page.getByRole('button', { name: 'Continue to payment' }).click()
    await expect(page).toHaveURL(/checkout\/[0-9a-f-]+/)
    await page.getByRole('button', { name: 'Place order and pay' }).click()
    await page.getByRole('button', { name: /^Pay ₹/ }).click()
    await expect(page.getByText('Thank you! Your order has been placed.')).toBeVisible()
    await expect(page.getByText('Confirmed').first()).toBeVisible()
  })

  test('orders page lists orders and an order opens with its status', async ({ page }) => {
    await signIn(page, 'rahul_k', env.SEED_PASSWORD)
    await page.goto('/orders')
    await expect(page.getByRole('heading', { name: /orders/i }).first()).toBeVisible()
    await page.getByRole('list').getByRole('link').first().click()
    await expect(page.getByText(/ORD-\d{8}-/).first()).toBeVisible()
  })
})

test.describe('Staff pages', () => {
  test('super administrator opens reports, audit trail and platform configuration', async ({ page }) => {
    await mfaSignIn(page, 'superadmin', 'Super Admin dashboard')
    await page.goto('/super-admin/reports')
    await expect(page.getByRole('heading', { name: 'Reports' })).toBeVisible()
    await expect(page.getByText('Sales and orders')).toBeVisible()
    await page.goto('/super-admin/system-audit')
    await expect(page.getByRole('heading', { name: 'Audit trail' })).toBeVisible()
    await expect(page.getByText('Events recorded')).toBeVisible()
    await page.goto('/super-admin/config')
    await expect(page.getByRole('heading', { name: 'Platform configuration' })).toBeVisible()
    await page.getByRole('tab', { name: 'System health' }).click()
    await expect(page.getByText(/\d+ of \d+ up/)).toBeVisible()
    await page.getByRole('tab', { name: 'Feature flags' }).click()
    await expect(page.getByText('maintenance_banner')).toBeVisible()
  })

  test('seller sees inventory, orders and finance pages; a customer cannot open them', async ({ page, browser }) => {
    await signIn(page, 'abc_electronics', env.SEED_PASSWORD)
    for (const [path, heading] of [['/seller/inventory', /inventory/i], ['/seller/orders', /orders/i], ['/seller/earnings', /finance|earnings|settlement/i]] as const) {
      await page.goto(path)
      await expect(page.getByRole('heading', { name: heading }).first()).toBeVisible()
    }
    const other = await browser.newPage()
    await signIn(other, 'rahul_k', env.SEED_PASSWORD)
    await other.goto('/seller/inventory')
    await expect(other.getByRole('heading', { name: /inventory/i })).toHaveCount(0)
    await other.close()
  })
})
