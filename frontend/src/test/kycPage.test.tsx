import { describe, expect, it, vi } from 'vitest'
import { render, screen } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { MemoryRouter } from 'react-router-dom'
import KycPage, { sellerTone } from '../features/seller/KycPage'
import { ToastProvider } from '../components/feedback'
import { sellerApi } from '../services/sellerApi'
import type { KycView } from '../types/sellers'

const view = (over: Partial<KycView['profile']> = {}, missing: string[] = []): KycView => ({
  profile: { id: 's1', sellerCode: 'SELL009', userId: 'u1', businessName: 'Fresh Goods', status: 'DRAFT', version: 0, createdAt: '2026-01-01T00:00:00Z', updatedAt: '2026-01-01T00:00:00Z', ...over },
  documents: [], bankAccount: null, history: [{ id: 'h1', toStatus: 'DRAFT', reason: 'Profile created', changedBy: 'u1', createdAt: '2026-01-01T00:00:00Z' }], missing,
})
const renderPage = () => render(
  <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
    <ToastProvider><MemoryRouter><KycPage /></MemoryRouter></ToastProvider>
  </QueryClientProvider>)

describe('KycPage', () => {
  it('offers profile creation when the seller has no profile yet (404)', async () => {
    vi.spyOn(sellerApi, 'profile').mockRejectedValue(Object.assign(new Error('nf'), { isAxiosError: true, response: { status: 404, data: {} } }))
    renderPage()
    expect(await screen.findByRole('button', { name: 'Create profile' })).toBeInTheDocument()
  })

  it('keeps Submit disabled until everything required is present and lists what is missing', async () => {
    vi.spyOn(sellerApi, 'profile').mockResolvedValue(view({}, ['PAN document', 'bank account']))
    renderPage()
    expect(await screen.findByText(/Still needed: PAN document, bank account/)).toBeInTheDocument()
    expect(screen.getByRole('button', { name: 'Submit for review' })).toBeDisabled()
  })

  it('locks editing while under review and validates the bank form when editable', async () => {
    vi.spyOn(sellerApi, 'profile').mockResolvedValue(view({ status: 'UNDER_REVIEW' }))
    const { unmount } = renderPage()
    expect(await screen.findByText(/being reviewed/)).toBeInTheDocument()
    expect(screen.queryByRole('button', { name: 'Upload' })).not.toBeInTheDocument()
    unmount()
    vi.spyOn(sellerApi, 'profile').mockResolvedValue(view())
    const save = vi.spyOn(sellerApi, 'saveBank')
    renderPage()
    const user = userEvent.setup()
    await user.click(await screen.findByRole('button', { name: 'Save bank account' }))
    expect(await screen.findByText(/Invalid IFSC/)).toBeInTheDocument()
    expect(save).not.toHaveBeenCalled()
  })

  it('maps statuses to badge tones', () => {
    expect(sellerTone('APPROVED')).toBe('green'); expect(sellerTone('SUSPENDED')).toBe('red'); expect(sellerTone('UNDER_REVIEW')).toBe('amber'); expect(sellerTone('DRAFT')).toBe('slate')
  })
})
