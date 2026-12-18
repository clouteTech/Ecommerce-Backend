import { describe, it, expect, vi, beforeEach } from 'vitest'
import { render, screen } from '@testing-library/react'
import { Provider } from 'react-redux'
import { MemoryRouter, Route, Routes } from 'react-router-dom'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import PortalLayout from '../layouts/PortalLayout'
import Can from '../components/Can'
import { adminApi } from '../services/adminApi'
import { requiredFor } from '../routes/nav'
import { makeStore } from '../store'
import type { User, UserType } from '../types/auth'

const user = (t: UserType): User => ({ id: '1', username: 'john', email: 'john@x.co', userType: t, status: 'ACTIVE', roles: [t] })

function holds(...permissions: string[]) {
  vi.spyOn(adminApi, 'myAccess').mockResolvedValue({ userId: '1', roles: ['PRODUCT_MANAGER'], permissions })
}

function renderAt(path: string, type: UserType = 'ADMIN') {
  return render(
    <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
      <Provider store={makeStore({ auth: { user: user(type), ready: true } })}>
        <MemoryRouter initialEntries={[path]}>
          <Routes>
            <Route element={<PortalLayout />}>
              <Route path="*" element={<div>page body<Can permission="PRODUCT_EXPORT"><button>Export CSV</button></Can><Can permission="PRODUCT_DELETE"><button>Delete</button></Can></div>} />
            </Route>
          </Routes>
        </MemoryRouter>
      </Provider>
    </QueryClientProvider>)
}

describe('permission-based UI', () => {
  beforeEach(() => vi.restoreAllMocks())

  it('shows only the menu entries and buttons the permissions allow', async () => {
    holds('PRODUCT_VIEW', 'PRODUCT_EXPORT')
    renderAt('/admin/product-management')
    expect(await screen.findByRole('button', { name: 'Export CSV' })).toBeInTheDocument()
    expect(screen.queryByRole('button', { name: 'Delete' })).not.toBeInTheDocument()
    expect(screen.getByRole('link', { name: 'Product management' })).toBeInTheDocument()
    expect(screen.queryByRole('link', { name: 'Users' })).not.toBeInTheDocument()
    expect(screen.queryByRole('link', { name: 'Refunds' })).not.toBeInTheDocument()
  })

  it('refuses a page opened by URL without its permission', async () => {
    holds('PRODUCT_VIEW')
    renderAt('/admin/users')
    expect(await screen.findByText(/do not have permission/)).toBeInTheDocument()
    expect(screen.queryByText('page body')).not.toBeInTheDocument()
  })

  it('takes the requirement from the menu entry, including sub-pages but not lookalike paths', () => {
    expect(requiredFor('ADMIN', '/admin/products/42')).toEqual(['MODERATE_PRODUCTS'])
    expect(requiredFor('ADMIN', '/admin/product-management')).toEqual(['PRODUCT_VIEW'])
    expect(requiredFor('ADMIN', '/admin')).toBeUndefined()
    expect(requiredFor('SUPER_ADMIN', '/super-admin/roles')).toBeUndefined()
  })
})
