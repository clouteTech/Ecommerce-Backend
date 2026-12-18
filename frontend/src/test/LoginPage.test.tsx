import { describe, it, expect, vi, beforeEach } from 'vitest'
import { render, screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { Provider } from 'react-redux'
import { MemoryRouter, Route, Routes } from 'react-router-dom'
import LoginPage from '../features/auth/LoginPage'
import { makeStore } from '../store'
import { authApi } from '../services/authApi'
import { getAccessToken, setAccessToken } from '../services/apiClient'

vi.mock('../services/authApi', async (orig) => ({ ...(await orig<typeof import('../services/authApi')>()), authApi: { login: vi.fn(), verifyMfa: vi.fn() } }))

const customer = { id: '1', username: 'rahul_k', email: 'r@x.co', userType: 'CUSTOMER' as const, status: 'ACTIVE', roles: ['CUSTOMER'] }

function setup() {
  const store = makeStore({ auth: { user: null, ready: true } })
  render(
    <Provider store={store}><MemoryRouter initialEntries={['/login']}>
      <Routes>
        <Route path="/login" element={<LoginPage />} />
        <Route path="/customer" element={<div>customer home</div>} />
      </Routes>
    </MemoryRouter></Provider>)
  return store
}

describe('LoginPage', () => {
  beforeEach(() => { vi.clearAllMocks(); setAccessToken(null) })

  it('shows validation errors and does not call the API on empty submit', async () => {
    setup()
    await userEvent.click(screen.getByRole('button', { name: /sign in/i }))
    expect(await screen.findByText('Enter your email or username')).toBeInTheDocument()
    expect(authApi.login).not.toHaveBeenCalled()
  })

  it('signs in, keeps the token in memory and opens the role home', async () => {
    vi.mocked(authApi.login).mockResolvedValue({ mfaRequired: false, accessToken: 'tok', expiresIn: 900, user: customer })
    const store = setup()
    await userEvent.type(screen.getByLabelText('Email or username'), 'rahul_k')
    await userEvent.type(screen.getByLabelText('Password'), 'Demo@12345')
    await userEvent.click(screen.getByRole('button', { name: /sign in/i }))
    expect(await screen.findByText('customer home')).toBeInTheDocument()
    expect(getAccessToken()).toBe('tok')
    expect(store.getState().auth.user?.username).toBe('rahul_k')
    expect(localStorage.length).toBe(0)
  })

  it('shows the server error for bad credentials', async () => {
    vi.mocked(authApi.login).mockRejectedValue({ isAxiosError: true, message: 'x', response: { status: 401, data: { code: 'INVALID_CREDENTIALS', message: 'Invalid credentials' } } })
    setup()
    await userEvent.type(screen.getByLabelText('Email or username'), 'rahul_k')
    await userEvent.type(screen.getByLabelText('Password'), 'wrong')
    await userEvent.click(screen.getByRole('button', { name: /sign in/i }))
    expect(await screen.findByRole('alert')).toHaveTextContent('Invalid credentials')
  })

  it('asks for the authenticator code when MFA is required, then signs in', async () => {
    vi.mocked(authApi.login).mockResolvedValue({ mfaRequired: true, challengeId: 'c1' })
    vi.mocked(authApi.verifyMfa).mockResolvedValue({ mfaRequired: false, accessToken: 'tok2', expiresIn: 900, user: { ...customer, userType: 'CUSTOMER' } })
    setup()
    await userEvent.type(screen.getByLabelText('Email or username'), 'admin01')
    await userEvent.type(screen.getByLabelText('Password'), 'Demo@12345')
    await userEvent.click(screen.getByRole('button', { name: /sign in/i }))
    await userEvent.type(await screen.findByLabelText('Authentication code'), '123456')
    await userEvent.click(screen.getByRole('button', { name: /verify and sign in/i }))
    await waitFor(() => expect(authApi.verifyMfa).toHaveBeenCalledWith('c1', '123456'))
    expect(await screen.findByText('customer home')).toBeInTheDocument()
  })
})