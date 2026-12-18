import { describe, expect, it, vi } from 'vitest'
import { render, screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { MemoryRouter } from 'react-router-dom'
import AcceptInvitePage from '../features/auth/AcceptInvitePage'
import { adminMgmtApi } from '../services/adminMgmtApi'

const renderAt = (url: string) => render(
  <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
    <MemoryRouter initialEntries={[url]}><AcceptInvitePage /></MemoryRouter>
  </QueryClientProvider>)

describe('AcceptInvitePage', () => {
  it('explains an incomplete link', () => {
    renderAt('/accept-invite')
    expect(screen.getByRole('alert')).toHaveTextContent('incomplete')
  })

  it('rejects a weak password locally and walks password -> TOTP -> done', async () => {
    vi.spyOn(adminMgmtApi, 'validateInvite').mockResolvedValue({ adminCode: 'ADMIN009', fullName: 'Nina Rao', email: 'n@x.io', expiresAt: '2030-01-01T00:00:00Z' })
    const accept = vi.spyOn(adminMgmtApi, 'acceptInvite').mockResolvedValue({ secret: 'JBSWY3DPEHPK3PXP', otpauthUri: 'otpauth://totp/MarketHub:n@x.io?secret=JBSWY3DPEHPK3PXP' })
    const confirm = vi.spyOn(adminMgmtApi, 'confirmInvite').mockResolvedValue({ status: 'ACTIVE' })
    const user = userEvent.setup()
    renderAt('/accept-invite?token=abc')
    await screen.findByText(/Nina Rao/)
    await user.type(screen.getByLabelText('New password'), 'weak'); await user.type(screen.getByLabelText('Confirm password'), 'weak')
    await user.click(screen.getByRole('button', { name: 'Continue' }))
    expect(await screen.findByText('At least 8 characters')).toBeInTheDocument()
    expect(accept).not.toHaveBeenCalled()
    await user.clear(screen.getByLabelText('New password')); await user.clear(screen.getByLabelText('Confirm password'))
    await user.type(screen.getByLabelText('New password'), 'Adm1nStrong!'); await user.type(screen.getByLabelText('Confirm password'), 'Adm1nStrong!')
    await user.click(screen.getByRole('button', { name: 'Continue' }))
    expect(await screen.findByTestId('manual-key')).toHaveTextContent('JBSWY3DPEHPK3PXP')
    await user.type(screen.getByLabelText('Authentication code'), '12345')
    await user.click(screen.getByRole('button', { name: 'Activate account' }))
    expect(await screen.findByText('Enter the 6-digit code')).toBeInTheDocument()
    await user.type(screen.getByLabelText('Authentication code'), '6')
    await user.click(screen.getByRole('button', { name: 'Activate account' }))
    await waitFor(() => expect(confirm).toHaveBeenCalledWith('abc', '123456'))
    expect(await screen.findByText('You are all set')).toBeInTheDocument()
  })
})