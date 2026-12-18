import { describe, it, expect } from 'vitest'
import { render, screen } from '@testing-library/react'
import { Provider } from 'react-redux'
import { MemoryRouter, Route, Routes } from 'react-router-dom'
import ProtectedRoute from '../routes/ProtectedRoute'
import { makeStore } from '../store'
import type { User, UserType } from '../types/auth'

const user = (t: UserType): User => ({ id: '1', username: 'u', email: 'u@x.co', userType: t, status: 'ACTIVE', roles: [t] })

function renderAt(path: string, auth: { user: User | null; ready: boolean }, allow?: UserType[]) {
  return render(
    <Provider store={makeStore({ auth })}>
      <MemoryRouter initialEntries={[path]}>
        <Routes>
          <Route path="/login" element={<div>login page</div>} />
          <Route path="/unauthorized" element={<div>denied page</div>} />
          <Route element={<ProtectedRoute allow={allow} />}><Route path="/admin" element={<div>admin area</div>} /></Route>
        </Routes>
      </MemoryRouter>
    </Provider>)
}

describe('ProtectedRoute', () => {
  it('shows a spinner until the session check finishes', () => {
    renderAt('/admin', { user: null, ready: false }, ['ADMIN'])
    expect(screen.getByRole('status')).toBeInTheDocument()
  })
  it('sends anonymous visitors to login', () => {
    renderAt('/admin', { user: null, ready: true }, ['ADMIN'])
    expect(screen.getByText('login page')).toBeInTheDocument()
  })
  it('blocks the wrong role', () => {
    renderAt('/admin', { user: user('CUSTOMER'), ready: true }, ['ADMIN'])
    expect(screen.getByText('denied page')).toBeInTheDocument()
  })
  it('allows the right role', () => {
    renderAt('/admin', { user: user('ADMIN'), ready: true }, ['ADMIN'])
    expect(screen.getByText('admin area')).toBeInTheDocument()
  })
})