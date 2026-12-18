import { test, expect, type Page } from '@playwright/test'
import { API, createCustomer, env, mfaSignIn, signIn } from './helpers'

const stamp = Date.now().toString().slice(-6)
const roleCode = `QA_E2E_${stamp}`
const roleName = `QA E2E ${stamp}`

test.describe.serial('Super Admin console', () => {
  let page: Page
  let customer: { username: string; email: string; password: string }

  test.beforeAll(async ({ browser }) => {
    page = await (await browser.newContext()).newPage()
    customer = await createCustomer('adm')
    await mfaSignIn(page, 'superadmin', 'Super Admin dashboard')
  })
  test.afterAll(async () => { await page.context().close() })

  test('menu shows every management area; dashboard shows granted permissions', async () => {
    const nav = page.getByRole('navigation', { name: 'Main' })
    for (const l of ['Users', 'Roles', 'Permissions', 'Access policies', 'Role assignments', 'Permission audit']) await expect(nav.getByRole('link', { name: l })).toBeVisible()
    await expect(page.getByText(/\d+ permissions granted/)).toBeVisible()
  })

  test('roles: system roles listed; create a role and grant permissions', async () => {
    await page.getByRole('navigation', { name: 'Main' }).getByRole('link', { name: 'Roles' }).click()
    for (const c of ['SUPER_ADMIN', 'ADMIN', 'SELLER', 'CUSTOMER']) await expect(page.getByText(c, { exact: true }).first()).toBeVisible()
    await page.getByRole('button', { name: 'New role' }).click()
    await page.getByLabel('Code').fill('bad code')
    await page.getByLabel('Name').fill(roleName)
    await page.getByRole('button', { name: 'Create role' }).click()
    await expect(page.getByText('UPPER_SNAKE_CASE, 3-40 characters')).toBeVisible()
    await page.getByLabel('Code').fill(roleCode)
    await page.getByRole('button', { name: 'Create role' }).click()
    await expect(page.getByText('Role created')).toBeVisible()
    const row = page.getByRole('row').filter({ hasText: roleCode })
    await row.getByRole('button', { name: 'Permissions' }).click()
    const dlg = page.getByRole('dialog')
    await expect(dlg.getByRole('checkbox', { name: /CREATE_ADMIN/ })).toBeDisabled() // super-admin-only
    await dlg.getByRole('checkbox', { name: /VIEW_REPORTS/ }).check()
    await dlg.getByRole('button', { name: 'Save permissions' }).click()
    await expect(page.getByText(`Permissions of ${roleCode} saved`)).toBeVisible()
    await expect(page.getByRole('row').filter({ hasText: roleCode }).getByRole('cell').nth(3)).toHaveText('1')
  })

  test('SUPER_ADMIN role is read-only', async () => {
    await page.getByRole('row').filter({ hasText: 'SUPER_ADMIN' }).getByRole('button', { name: 'View' }).click()
    await expect(page.getByText('always holds every permission')).toBeVisible()
    await expect(page.getByRole('button', { name: 'Save permissions' })).toHaveCount(0)
    await page.getByRole('button', { name: 'Close', exact: true }).first().click()
  })

  test('assign the role to a user, then revoke it', async () => {
    await page.getByRole('navigation', { name: 'Main' }).getByRole('link', { name: 'Role assignments' }).click()
    await page.getByRole('button', { name: 'Assign role' }).first().click()
    await page.getByLabel('Find user (name or email)').fill(customer.username)
    await expect(page.getByRole('option', { name: new RegExp(customer.username) })).toBeAttached()
    await page.getByLabel('User', { exact: true }).selectOption({ index: 1 })
    await page.getByRole('combobox', { name: 'Role', exact: true }).selectOption({ label: `${roleName} (${roleCode})` })
    await page.getByRole('dialog').getByRole('button', { name: 'Assign' }).click()
    await expect(page.getByText('Role assigned')).toBeVisible()
    const row = page.getByRole('row').filter({ hasText: roleCode })
    await expect(row).toBeVisible()
    await row.getByRole('button', { name: 'Revoke' }).click()
    await page.getByRole('dialog').getByRole('button', { name: 'Revoke' }).click()
    await expect(page.getByText('Assignment revoked')).toBeVisible()
    await expect(page.getByRole('row').filter({ hasText: roleCode })).toHaveCount(0) // active-only filter
  })

  test('policies: seeded ABAC rules visible; invalid JSON is rejected in the form', async () => {
    await page.getByRole('navigation', { name: 'Main' }).getByRole('link', { name: 'Access policies' }).click()
    await expect(page.getByText('ADMIN_MANAGE_USERS_NON_PRIVILEGED')).toBeVisible()
    await page.getByRole('button', { name: 'New policy' }).click()
    await page.getByLabel('Code').fill(`E2E_POLICY_${stamp}`)
    await page.getByRole('combobox', { name: 'Permission', exact: true }).selectOption('VIEW_REPORTS')
    await page.getByLabel('Condition (JSON)').fill('{ not json')
    await page.getByRole('button', { name: 'Save policy' }).click()
    await expect(page.getByText('Not valid JSON')).toBeVisible()
    await page.getByLabel('Condition (JSON)').fill('{"subject.userType":"SELLER","request.method":["GET"]}')
    await page.getByRole('button', { name: 'Save policy' }).click()
    await expect(page.getByText('Policy saved')).toBeVisible()
    await expect(page.getByText(`E2E_POLICY_${stamp}`)).toBeVisible()
  })

  test('permission audit records the changes made above', async () => {
    await page.getByRole('navigation', { name: 'Main' }).getByRole('link', { name: 'Permission audit' }).click()
    for (const a of ['ROLE_CREATED', 'ROLE_PERMISSIONS_SET', 'ROLE_ASSIGNED', 'ROLE_REVOKED', 'POLICY_CREATED']) await expect(page.getByText(a).first()).toBeVisible()
  })

  test('users: search, suspend (blocks sign-in) and reactivate', async () => {
    await page.getByRole('navigation', { name: 'Main' }).getByRole('link', { name: 'Users' }).click()
    await page.getByLabel('Search').fill(customer.username)
    const row = page.getByRole('row').filter({ hasText: customer.email })
    await expect(row).toBeVisible()
    await row.getByRole('button', { name: 'Suspend' }).click()
    await page.getByRole('dialog').getByRole('button', { name: 'Suspend' }).click()
    await expect(page.getByText(`${customer.username} is now SUSPENDED`)).toBeVisible()
    const blocked = await fetch(`${API}/api/auth/login`, { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ identifier: customer.email, password: customer.password }) })
    expect(blocked.status).toBe(403)
    await row.getByRole('button', { name: 'Reactivate' }).click()
    await page.getByRole('dialog').getByRole('button', { name: 'Reactivate' }).click()
    await expect(page.getByText(`${customer.username} is now ACTIVE`)).toBeVisible()
    const ok = await fetch(`${API}/api/auth/login`, { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ identifier: customer.email, password: customer.password }) })
    expect(ok.status).toBe(200)
    await page.getByLabel('Search').fill('superadmin')
    await expect(page.getByRole('row').filter({ hasText: 'superadmin@shop.com' }).getByRole('button')).toHaveCount(0) // Super Admin cannot be suspended
  })
})

test.describe.serial('Admin console', () => {
  let page: Page
  test.beforeAll(async ({ browser }) => {
    page = await (await browser.newContext()).newPage()
    await mfaSignIn(page, 'admin01', 'Admin dashboard')
  })
  test.afterAll(async () => { await page.context().close() })

  test('admin menu has no Super Admin areas and the portal is closed to them', async () => {
    const nav = page.getByRole('navigation', { name: 'Main' })
    await expect(nav.getByRole('link', { name: 'Users' })).toBeVisible()
    await expect(nav.getByRole('link', { name: 'Roles' })).toHaveCount(0)
    await page.goto('/super-admin/roles')
    await expect(page.getByRole('heading', { name: 'Access denied' })).toBeVisible()
  })

  test('admin can manage a customer account (ABAC allows non-privileged targets)', async () => {
    const c = await createCustomer('adm2')
    await page.goto('/admin/users')
    await page.getByLabel('Search').fill(c.username)
    const row = page.getByRole('row').filter({ hasText: c.email })
    await expect(row).toBeVisible()
    await row.getByRole('button', { name: 'Suspend' }).click()
    await page.getByRole('dialog').getByRole('button', { name: 'Suspend' }).click()
    await expect(page.getByText(`${c.username} is now SUSPENDED`)).toBeVisible()
  })
})

test('a seller cannot reach admin pages', async ({ page }) => {
  await signIn(page, 'abc_electronics', env.SEED_PASSWORD)
  await expect(page.getByRole('heading', { name: 'Seller dashboard' })).toBeVisible()
  await page.goto('/admin/users')
  await expect(page.getByRole('heading', { name: 'Access denied' })).toBeVisible()
})