import { test, expect, type Page } from '@playwright/test'
import { deflateSync } from 'node:zlib'
import { env, mfaSignIn, signIn } from './helpers'

const stamp = Date.now().toString().slice(-7)
const title = `E2E Gadget ${stamp}`
const sku = `E2E-${stamp}-A`
const png = (r: number, g: number, b: number) => {
  // minimal valid 1x1 PNG with the given pixel colour
  const crc = (buf: Buffer) => { let c, crcv = 0xffffffff; for (const byte of buf) { c = (crcv ^ byte) & 0xff; for (let k = 0; k < 8; k++) c = c & 1 ? 0xedb88320 ^ (c >>> 1) : c >>> 1; crcv = (crcv >>> 8) ^ c } return (crcv ^ 0xffffffff) >>> 0 }
  const chunk = (type: string, data: Buffer) => { const len = Buffer.alloc(4); len.writeUInt32BE(data.length); const td = Buffer.concat([Buffer.from(type), data]); const c = Buffer.alloc(4); c.writeUInt32BE(crc(td)); return Buffer.concat([len, td, c]) }
  const ihdr = Buffer.alloc(13); ihdr.writeUInt32BE(1, 0); ihdr.writeUInt32BE(1, 4); ihdr[8] = 8; ihdr[9] = 2
  return Buffer.concat([Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]), chunk('IHDR', ihdr), chunk('IDAT', deflateSync(Buffer.from([0, r, g, b]))), chunk('IEND', Buffer.alloc(0))])
}

test.describe('Guest storefront', () => {
  test('home, category navigation, search, filters, sorting and product details', async ({ page }) => {
    await page.goto('/')
    await expect(page.getByRole('heading', { name: /Everything you need/ })).toBeVisible()
    await expect(page.getByText('New arrivals')).toBeVisible()
    await expect(page.getByRole('link', { name: 'Nova X Smartphone' })).toBeVisible()
    await page.getByRole('navigation', { name: 'Categories' }).getByRole('link', { name: 'Electronics' }).click()
    await expect(page).toHaveURL(/categoryId=/)
    await expect(page.getByRole('link', { name: 'AeroBook Pro 15 Laptop' })).toBeVisible()
    await expect(page.getByRole('link', { name: 'Classic Cotton T-Shirt' })).toHaveCount(0)
    await page.getByRole('searchbox').or(page.getByLabel('Search products')).fill('shirt')
    await page.getByRole('button', { name: 'Search' }).click()
    await expect(page.getByRole('link', { name: 'Classic Cotton T-Shirt' })).toBeVisible()
    await expect(page.getByRole('link', { name: 'Nova Lite Smartphone' })).toHaveCount(0) // pending products never show
    await page.goto('/shop')
    await page.getByLabel('Sort by').selectOption('price_asc')
    const first = page.getByRole('link').filter({ hasText: 'from ₹' }).first()
    await expect(first).toContainText('599')
    await page.getByLabel('Min price').fill('50000')
    await page.getByRole('button', { name: 'Apply price' }).click()
    await expect(page.getByRole('link', { name: 'AeroBook Pro 15 Laptop' })).toBeVisible()
    await expect(page.getByRole('link', { name: 'Classic Cotton T-Shirt' })).toHaveCount(0)
    await page.getByRole('link', { name: 'AeroBook Pro 15 Laptop' }).click()
    await expect(page.getByRole('heading', { name: 'AeroBook Pro 15 Laptop' })).toBeVisible()
    await expect(page.getByTestId('price')).toContainText('58,999')
    await page.getByText('Core i7').click()
    await expect(page.getByTestId('price')).toContainText('72,999')
    await expect(page.getByText('Specifications')).toBeVisible()
    await expect(page.getByAltText('AeroBook Pro 15 Laptop').first()).toBeVisible()
  })

  test('an unknown or unpublished product shows an unavailable message', async ({ page }) => {
    await page.goto('/shop/products/does-not-exist')
    await expect(page.getByText('This product is not available.')).toBeVisible()
  })
})

test.describe.serial('Product workflow: seller -> admin -> guest', () => {
  let seller: Page; let admin: Page; let guest: Page

  test.beforeAll(async ({ browser }) => {
    seller = await (await browser.newContext()).newPage(); admin = await (await browser.newContext()).newPage(); guest = await (await browser.newContext()).newPage()
  })
  test.afterAll(async () => { await seller.context().close(); await admin.context().close(); await guest.context().close() })

  test('seller creates a draft with variant, price and image, then submits', async () => {
    await signIn(seller, 'abc_electronics', env.SEED_PASSWORD)
    await expect(seller.getByRole('heading', { name: 'Seller dashboard' })).toBeVisible()
    await seller.getByRole('navigation', { name: 'Main' }).getByRole('link', { name: 'Products' }).click()
    await expect(seller.getByText('Awaiting approval')).toBeVisible()
    await seller.getByRole('button', { name: 'Add product' }).click()
    await seller.getByRole('button', { name: 'Create draft' }).click()
    await expect(seller.getByText('Enter a title of at least 3 characters')).toBeVisible()
    await seller.getByLabel('Title', { exact: true }).fill(title)
    await seller.getByLabel('Category').selectOption({ label: '— Mobiles' })
    await seller.getByLabel('Brand').fill('E2ECo')
    await seller.getByLabel('Storage *').selectOption('128 GB')
    await seller.getByLabel('Description', { exact: true }).fill('A product created by the browser test suite with enough description text.')
    await seller.getByRole('button', { name: 'Add specification' }).click()
    await seller.getByLabel('Specification 1 name').fill('Weight'); await seller.getByLabel('Specification 1 value').fill('180 g')
    await seller.getByRole('button', { name: 'Create draft' }).click()
    await expect(seller.getByText('Draft created')).toBeVisible()
    await expect(seller.getByRole('heading', { name: title })).toBeVisible()
    await seller.getByRole('button', { name: 'Submit for approval' }).click()
    await expect(seller.getByText(/Still needed: .*variant/)).toBeVisible()
    await seller.getByLabel('SKU', { exact: true }).fill(sku)
    await seller.getByLabel('Attributes').fill('Color=Black')
    await seller.getByRole('button', { name: 'Add variant' }).click()
    await expect(seller.getByText('Variant added')).toBeVisible()
    await seller.getByLabel(`Price for ${sku}`, { exact: true }).fill('12.345')
    await seller.getByRole('button', { name: `Save price for ${sku}` }).click()
    await expect(seller.getByText(/at most 2 decimals/)).toBeVisible()
    await seller.getByLabel(`Price for ${sku}`, { exact: true }).fill('12999.50')
    await seller.getByRole('button', { name: `Save price for ${sku}` }).click()
    await expect(seller.getByText('Price saved')).toBeVisible()
    await expect(seller.getByText('Current ₹12,999.50')).toBeVisible()
    await seller.getByLabel('Product image file').setInputFiles({ name: 'photo.png', mimeType: 'image/png', buffer: png(200, 30, 30) })
    await expect(seller.getByText('Image uploaded')).toBeVisible()
    await expect(seller.getByText('Primary', { exact: true })).toBeVisible()
    await seller.getByLabel('Product image file').setInputFiles({ name: 'bad.png', mimeType: 'image/png', buffer: Buffer.from('not an image at all') })
    await expect(seller.getByText(/Only PNG, JPEG or WebP|accepted/).first()).toBeVisible()
    await seller.getByRole('button', { name: 'Submit for approval' }).click()
    await expect(seller.getByText('Submitted for approval')).toBeVisible()
    await expect(seller.getByText('Waiting for moderator review.')).toBeVisible()
    await expect(seller.getByRole('button', { name: 'Save changes' })).toHaveCount(0)
  })

  test('the pending product is invisible to guests', async () => {
    await guest.goto(`/shop?q=${encodeURIComponent(title)}`)
    // Search is fuzzy, so unrelated look-alike products from earlier runs may be listed; this exact (still pending) product must not be.
    await expect(guest.getByRole('heading', { name: /Results for/ })).toBeVisible()
    await expect(guest.getByText(title, { exact: true })).toHaveCount(0)
  })

  test('admin requests changes, seller fixes and resubmits, admin approves', async () => {
    await mfaSignIn(admin, 'admin01', 'Admin dashboard')
    await admin.getByRole('navigation', { name: 'Main' }).getByRole('link', { name: 'Products' }).click()
    await admin.getByLabel('Search').fill(title)
    await admin.getByRole('row').filter({ hasText: title }).getByRole('button', { name: 'Review' }).click()
    await expect(admin.getByRole('heading', { name: title })).toBeVisible()
    await expect(admin.getByText('₹12,999.50')).toBeVisible()
    await expect(admin.getByAltText('Product').first()).toBeVisible()
    await admin.getByRole('button', { name: 'Request changes' }).click()
    const dlg = admin.getByRole('dialog')
    await expect(dlg.getByRole('button', { name: 'Request changes' })).toBeDisabled()
    await dlg.getByLabel(/Reason/).fill('Please add a longer description')
    await dlg.getByRole('button', { name: 'Request changes' }).click()
    await expect(admin.getByText(/Product is now Changes requested/)).toBeVisible()
    await seller.reload()
    await expect(seller.getByText(/A moderator asked for changes: Please add a longer description/)).toBeVisible()
    await seller.getByLabel('Description', { exact: true }).fill('A product created by the browser test suite. Now with a much longer and more helpful description.')
    await seller.getByRole('button', { name: 'Save changes' }).click()
    await expect(seller.getByText('Product saved')).toBeVisible()
    await seller.getByRole('button', { name: 'Submit for approval' }).click()
    await expect(seller.getByText('Submitted for approval')).toBeVisible()
    await admin.reload()
    await admin.getByRole('button', { name: 'Approve' }).click()
    await admin.getByRole('dialog').getByRole('button', { name: 'Approve product' }).click()
    await expect(admin.getByText(/Product is now Approved/)).toBeVisible()
  })

  test('seller publishes; the guest can find and open it; admin takes it down', async () => {
    await seller.reload()
    await seller.getByRole('button', { name: 'Publish', exact: true }).click()
    await expect(seller.getByText('Product is now Published')).toBeVisible()
    // the search index is updated from the published event (a moment later), so retry the search until the product appears
    await expect(async () => {
      await guest.goto(`/shop?q=${encodeURIComponent(title)}`)
      await expect(guest.getByRole('link', { name: title })).toBeVisible({ timeout: 2000 })
    }).toPass({ timeout: 30_000 })
    await guest.getByRole('link', { name: title }).click()
    await expect(guest.getByRole('heading', { name: title })).toBeVisible()
    await expect(guest.getByTestId('price')).toContainText('12,999.50')
    await expect(guest.getByText('Weight')).toBeVisible()
    await admin.reload()
    await admin.getByRole('button', { name: 'Take down' }).click()
    await admin.getByRole('dialog').getByLabel(/Reason/).fill('E2E takedown')
    await admin.getByRole('dialog').getByRole('button', { name: 'Take down product' }).click()
    await expect(admin.getByText(/Product is now Approved/)).toBeVisible()
    await guest.reload()
    await expect(guest.getByText('This product is not available.')).toBeVisible()
  })

  test('admin manages categories and attributes; role guards hold', async () => {
    await admin.getByRole('navigation', { name: 'Main' }).getByRole('link', { name: 'Categories' }).click()
    await admin.getByRole('button', { name: 'New category' }).click()
    await admin.getByRole('dialog').getByLabel('Name').fill(`E2E Cat ${stamp}`)
    await admin.getByRole('dialog').getByRole('button', { name: 'Create' }).click()
    await expect(admin.getByText('Category created')).toBeVisible()
    await admin.locator('li', { hasText: `E2E Cat ${stamp}` }).first().getByRole('button', { name: 'Attributes' }).click()
    await admin.getByLabel('Attribute name').fill('Finish')
    await admin.getByLabel('Type').selectOption('ENUM')
    await admin.getByLabel('Options (comma separated)').fill('Matte, Glossy')
    await admin.getByRole('button', { name: 'Add', exact: true }).click()
    await expect(admin.getByText('Attribute added')).toBeVisible()
    await expect(admin.getByText('Matte, Glossy')).toBeVisible()
    await seller.goto('/admin/products')
    await expect(seller).toHaveURL(/unauthorized|\/seller/)
  })
})
