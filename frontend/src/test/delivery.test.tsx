import { describe, it, expect, vi, beforeEach } from 'vitest'
import { render, screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import type { ReactNode } from 'react'
import { CartDeliveryEstimates, CheckoutDeliveryEstimate, OrderDeliveryDetails, PincodeForm, ProductDeliveryCheck } from '../features/delivery/DeliveryEstimate'
import { formatDeliveryWindow, pincodeError, shippingApi, type DeliveryEstimate } from '../services/shippingApi'

function wrap(ui: ReactNode) {
  const qc = new QueryClient({ defaultOptions: { queries: { retry: false }, mutations: { retry: false } } })
  return render(<QueryClientProvider client={qc}>{ui}</QueryClientProvider>)
}

// Fixture: distance is the Haversine value between the real coordinates of 600001 and 560001 (see shipping V3 migration).
const available: DeliveryEstimate = {
  serviceable: true, deliverable: true, pincode: '560001', status: 'SERVICEABLE', message: 'Delivery available',
  destination: { pincode: '560001', placeName: 'Sampangirama Nagar', district: 'Bengaluru Urban', state: 'Karnataka' },
  shippingMethod: 'STANDARD', distanceBasis: 'STRAIGHT_LINE', calculatedAt: '2026-12-17T04:30:00Z',
  deliveryEstimates: [{ sku: 'ZEN-14-I5', quantity: 1, status: 'DELIVERABLE', warehouseCode: 'MAIN', warehouseCity: 'Chennai', distanceKm: 290.3, processingDays: 1, minDeliveryDays: 3, maxDeliveryDays: 5, estimatedDispatchDate: '2026-12-18', estimatedDeliveryStart: '2026-12-23', estimatedDeliveryEnd: '2026-12-26' }],
  shipments: [{ warehouseCode: 'MAIN', warehouseCity: 'Chennai', skus: ['ZEN-14-I5'], distanceKm: 290.3, estimatedDeliveryStart: '2026-12-23', estimatedDeliveryEnd: '2026-12-26' }],
  splitShipment: false, estimatedDeliveryStart: '2026-12-23', estimatedDeliveryEnd: '2026-12-26', codAvailable: true,
}
const notServiceable: DeliveryEstimate = {
  ...available, serviceable: false, deliverable: false, pincode: '799001', status: 'NOT_SERVICEABLE',
  message: 'We do not deliver to 799001 yet.', deliveryEstimates: [], shipments: [], estimatedDeliveryStart: null, estimatedDeliveryEnd: null,
}
const split: DeliveryEstimate = {
  ...available,
  deliveryEstimates: [
    available.deliveryEstimates[0],
    { sku: 'AERO-15-I7', quantity: 1, status: 'DELIVERABLE', warehouseCode: 'WH-DEL-01', warehouseCity: 'New Delhi', distanceKm: 1740.6, minDeliveryDays: 7, maxDeliveryDays: 10, estimatedDeliveryStart: '2026-12-30', estimatedDeliveryEnd: '2027-01-04' },
    { sku: 'QA-PHX1-BLK', quantity: 50, status: 'INSUFFICIENT_STOCK' },
  ],
  shipments: [available.shipments[0], { warehouseCode: 'WH-DEL-01', warehouseCity: 'New Delhi', skus: ['AERO-15-I7'], distanceKm: 1740.6, estimatedDeliveryStart: '2026-12-30', estimatedDeliveryEnd: '2027-01-04' }],
  splitShipment: true, deliverable: false, estimatedDeliveryEnd: '2027-01-04',
}

beforeEach(() => { vi.restoreAllMocks(); localStorage.clear() })

describe('pincode validation', () => {
  it.each([
    ['', 'Enter a 6-digit pincode'],
    ['5600', 'A pincode has exactly 6 digits'],
    ['056001', 'A pincode cannot start with 0'],
    ['56000a', 'A pincode has digits only'],
  ])('rejects %j', (v, msg) => expect(pincodeError(v)).toBe(msg))
  it('accepts a 6-digit pincode', () => expect(pincodeError('560001')).toBeNull())

  it('shows the error and does not call the API for a short pincode', async () => {
    const onCheck = vi.fn()
    wrap(<PincodeForm onCheck={onCheck} />)
    await userEvent.type(screen.getByLabelText('Delivery to'), '5600')
    await userEvent.click(screen.getByRole('button', { name: 'Check' }))
    expect(screen.getByRole('alert')).toHaveTextContent('A pincode has exactly 6 digits')
    expect(onCheck).not.toHaveBeenCalled()
  })

  it('keeps digits only and at most six', async () => {
    wrap(<PincodeForm onCheck={vi.fn()} />)
    const input = screen.getByLabelText('Delivery to')
    await userEvent.type(input, '56a00-0123')
    expect(input).toHaveValue('560001')
  })
})

describe('ProductDeliveryCheck', () => {
  it('checks the pincode and shows available delivery with the date', async () => {
    const spy = vi.spyOn(shippingApi, 'productEstimate').mockResolvedValue(available)
    wrap(<ProductDeliveryCheck productId="p-1" sku="ZEN-14-I5" />)
    await userEvent.type(screen.getByLabelText('Delivery to'), '560001')
    await userEvent.click(screen.getByRole('button', { name: 'Check' }))
    expect(await screen.findByText('Delivery available')).toBeInTheDocument()
    expect(screen.getByTestId('delivery-window')).toHaveTextContent(formatDeliveryWindow('2026-12-23', '2026-12-26'))
    expect(screen.getByText(/about 290 km away \(straight line\)/)).toBeInTheDocument()
    expect(spy).toHaveBeenCalledWith('p-1', '560001', 'ZEN-14-I5', 1)
    expect(localStorage.getItem('shop.deliveryPincode')).toBe('560001')
  })

  it('shows delivery not available for a non-serviceable pincode', async () => {
    vi.spyOn(shippingApi, 'productEstimate').mockResolvedValue(notServiceable)
    wrap(<ProductDeliveryCheck productId="p-1" sku="ZEN-14-I5" />)
    await userEvent.type(screen.getByLabelText('Delivery to'), '799001')
    await userEvent.click(screen.getByRole('button', { name: 'Check' }))
    expect(await screen.findByText('Delivery not available')).toBeInTheDocument()
    expect(screen.getByText('We do not deliver to 799001 yet.')).toBeInTheDocument()
  })

  it('shows a loading state while checking', async () => {
    let resolve!: (e: DeliveryEstimate) => void
    vi.spyOn(shippingApi, 'productEstimate').mockReturnValue(new Promise((r) => { resolve = r }))
    wrap(<ProductDeliveryCheck productId="p-1" sku="ZEN-14-I5" />)
    await userEvent.type(screen.getByLabelText('Delivery to'), '560001')
    await userEvent.click(screen.getByRole('button', { name: 'Check' }))
    expect(await screen.findByText('Checking delivery…')).toBeInTheDocument()
    resolve(available)
    expect(await screen.findByText('Delivery available')).toBeInTheDocument()
    expect(screen.queryByText('Checking delivery…')).not.toBeInTheDocument()
  })

  it('shows the server message when the API fails', async () => {
    vi.spyOn(shippingApi, 'productEstimate').mockRejectedValue({ isAxiosError: true, response: { status: 503, data: { code: 'PINCODE_LOOKUP_UNAVAILABLE', message: 'We cannot check this pincode right now. Please try again shortly.' } } })
    wrap(<ProductDeliveryCheck productId="p-1" sku="ZEN-14-I5" />)
    await userEvent.type(screen.getByLabelText('Delivery to'), '560001')
    await userEvent.click(screen.getByRole('button', { name: 'Check' }))
    expect(await screen.findByText('We cannot check this pincode right now. Please try again shortly.')).toBeInTheDocument()
  })

  it('re-checks the remembered pincode automatically', async () => {
    localStorage.setItem('shop.deliveryPincode', '560001')
    const spy = vi.spyOn(shippingApi, 'productEstimate').mockResolvedValue(available)
    wrap(<ProductDeliveryCheck productId="p-1" sku="ZEN-14-I5" />)
    expect(await screen.findByText('Delivery available')).toBeInTheDocument()
    expect(spy).toHaveBeenCalledTimes(1)
  })
})

describe('CartDeliveryEstimates', () => {
  it('lists per-item dates and the split shipment', async () => {
    localStorage.setItem('shop.deliveryPincode', '560001')
    const spy = vi.spyOn(shippingApi, 'estimate').mockResolvedValue(split)
    wrap(<CartDeliveryEstimates items={[{ sku: 'ZEN-14-I5', quantity: 1 }, { sku: 'AERO-15-I7', quantity: 1 }, { sku: 'QA-PHX1-BLK', quantity: 50 }]}
      titles={{ 'ZEN-14-I5': 'Zen 14', 'AERO-15-I7': 'Aero 15', 'QA-PHX1-BLK': 'Phoenix' }} />)
    expect(await screen.findByTestId('split-shipment')).toHaveTextContent('Your order will arrive in 2 packages')
    expect(screen.getByText('Partly available')).toBeInTheDocument()
    expect(screen.getByText('Not enough stock')).toBeInTheDocument()
    expect(screen.getByTestId('split-shipment')).toHaveTextContent('From New Delhi: Aero 15')
    expect(spy).toHaveBeenCalledWith('560001', expect.arrayContaining([{ sku: 'QA-PHX1-BLK', quantity: 50 }]))
  })

  it('recalculates when the pincode changes', async () => {
    const spy = vi.spyOn(shippingApi, 'estimate').mockResolvedValueOnce(available).mockResolvedValueOnce(notServiceable)
    wrap(<CartDeliveryEstimates items={[{ sku: 'ZEN-14-I5', quantity: 1 }]} titles={{}} />)
    const input = screen.getByLabelText('Delivery to')
    await userEvent.type(input, '560001')
    await userEvent.click(screen.getByRole('button', { name: 'Check' }))
    expect(await screen.findByText('Delivery available')).toBeInTheDocument()
    await userEvent.clear(input); await userEvent.type(input, '799001')
    await userEvent.click(screen.getByRole('button', { name: 'Check' }))
    expect(await screen.findByText('Delivery not available')).toBeInTheDocument()
    expect(spy).toHaveBeenNthCalledWith(2, '799001', [{ sku: 'ZEN-14-I5', quantity: 1 }])
  })
})

describe('CheckoutDeliveryEstimate', () => {
  it('asks for an address when none is chosen', () => {
    const spy = vi.spyOn(shippingApi, 'estimate')
    wrap(<CheckoutDeliveryEstimate items={[{ sku: 'ZEN-14-I5', quantity: 1 }]} titles={{}} />)
    expect(screen.getByText(/Choose a delivery address/)).toBeInTheDocument()
    expect(spy).not.toHaveBeenCalled()
  })

  it("revalidates the selected address's pincode and reports the result", async () => {
    vi.spyOn(shippingApi, 'estimate').mockResolvedValue(available)
    const onResult = vi.fn()
    wrap(<CheckoutDeliveryEstimate pincode="560001" items={[{ sku: 'ZEN-14-I5', quantity: 1 }]} titles={{ 'ZEN-14-I5': 'Zen 14' }} onResult={onResult} />)
    expect(await screen.findByTestId('delivery-window')).toBeInTheDocument()
    expect(screen.getByText('Zen 14')).toBeInTheDocument()
    await waitFor(() => expect(onResult).toHaveBeenLastCalledWith(available))
  })

  it('reports a non-serviceable address so checkout can block it', async () => {
    vi.spyOn(shippingApi, 'estimate').mockResolvedValue(notServiceable)
    const onResult = vi.fn()
    wrap(<CheckoutDeliveryEstimate pincode="799001" items={[{ sku: 'ZEN-14-I5', quantity: 1 }]} titles={{}} onResult={onResult} />)
    expect(await screen.findByText('Delivery not available')).toBeInTheDocument()
    await waitFor(() => expect(onResult).toHaveBeenLastCalledWith(notServiceable))
  })
})

describe('OrderDeliveryDetails', () => {
  it('shows order number, pincode, promised window and tracking', async () => {
    vi.spyOn(shippingApi, 'deliveryDetails').mockResolvedValue({
      orderId: 'o-1', orderNumber: 'ORD-20261217-ABC123', deliveryPincode: '560001', estimateStatus: 'CONFIRMED',
      estimatedDeliveryStart: '2026-12-23', estimatedDeliveryEnd: '2026-12-26', splitShipment: false, promised: available,
      shipments: [{ shipmentId: 's-1', carrier: 'BLUEDART', trackingNumber: 'BD123', status: 'IN_TRANSIT', estimatedDeliveryStart: '2026-12-23', estimatedDelivery: '2026-12-26', items: [{ sku: 'ZEN-14-I5', title: 'Zen 14', quantity: 1 }], events: [{ status: 'PICKED_UP', note: 'Picked up', location: 'Chennai', at: '2026-12-18T10:00:00Z' }] }],
    })
    wrap(<OrderDeliveryDetails orderId="o-1" />)
    expect(await screen.findByText('ORD-20261217-ABC123')).toBeInTheDocument()
    expect(screen.getByText('560001')).toBeInTheDocument()
    expect(screen.getByTestId('order-delivery-window')).toHaveTextContent(formatDeliveryWindow('2026-12-23', '2026-12-26'))
    expect(screen.getByText('BD123')).toBeInTheDocument()
    expect(screen.getByText(/Picked up, Chennai/)).toBeInTheDocument()
  })
})
