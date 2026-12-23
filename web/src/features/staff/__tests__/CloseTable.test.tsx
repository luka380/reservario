import { screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { create } from '@bufbuild/protobuf'
import { beforeEach, describe, expect, it } from 'vitest'
import { CloseTable } from '../CloseTable'
import { TableSessionSchema } from '@/api/gen/reservario/ordering/v1/order_service_pb.js'
import { fakeApi } from '@/test/api'
import { renderAt, signInAs } from '@/test/render'

const money = (amountMinor: number) => ({ amountMinor: String(amountMinor), currency: 'RSD' })
const bill = (total: number, paid: number) => ({
  id: { value: `b-${total}` },
  billNo: 1,
  status: paid >= total && total > 0 ? 'SETTLED' : 'OPEN',
  total: money(total),
  paid: money(paid),
})

const session = (reservationId?: string) =>
  create(TableSessionSchema, {
    id: { value: 's1' },
    status: 'OPEN',
    tableLabels: ['S1'],
    ...(reservationId ? { reservationId: { value: reservationId } } : {}),
  })

function api(bills: unknown[], reservationStatus = 'SEATED') {
  return fakeApi({
    'GET /me/permissions': () => ({ restaurantId: 'r1', roles: [], permissions: ['payment:take', 'order:modify'] }),
    'GET /restaurants/r1/sessions/s1/bills': () => ({ bills }),
    'POST /restaurants/r1/sessions/s1/close': () => ({ id: { value: 's1' }, status: 'CLOSED' }),
    'GET /reservations/v1': () => ({ id: { value: 'v1' }, status: reservationStatus }),
    'POST /reservations/v1/complete': () => ({ id: { value: 'v1' }, status: 'COMPLETED' }),
  })
}

const view = (open = session()) =>
  renderAt('/sala/tri-sesira/sto/s1', <CloseTable slug="tri-sesira" restaurantId="r1" session={open} />)

const button = () => screen.findByRole('button', { name: 'Zatvori sto' })

describe('closing a table', () => {
  beforeEach(() => signInAs({ restaurantId: 'r1', roles: ['SERVER'] }))

  it('closes a paid table and goes back to the floor', async () => {
    const calls = api([bill(112000, 112000)])
    view()

    await waitFor(async () => expect(await button()).toBeEnabled())
    await userEvent.click(await button())

    await waitFor(() => expect(screen.getByTestId('path')).toHaveTextContent('/sala/tri-sesira'))
    expect(screen.getByTestId('path')).not.toHaveTextContent('sto')
    expect(calls.filter((c) => c.method === 'POST').map((c) => c.url)).toEqual([
      '/restaurants/r1/sessions/s1/close',
    ])
  })

  it('refuses while a bill is unpaid, and says why', async () => {
    api([bill(56000, 56000), bill(56100, 0)])
    view()

    await waitFor(async () => expect(await button()).toHaveAttribute('title', 'Prvo naplatite sve račune'))
    expect(await button()).toBeDisabled()
  })

  it('lets a table that ordered nothing go', async () => {
    api([bill(0, 0)])
    view()

    await waitFor(async () => expect(await button()).toBeEnabled())
  })

  it('finishes the reservation too, or the floor goes on showing the table as taken', async () => {
    const calls = api([bill(112000, 112000)])
    view(session('v1'))

    await waitFor(async () => expect(await button()).toBeEnabled())
    await userEvent.click(await button())

    await waitFor(() =>
      expect(calls.filter((c) => c.method === 'POST').map((c) => c.url)).toEqual([
        '/restaurants/r1/sessions/s1/close',
        '/reservations/v1/complete',
      ]),
    )
  })

  it('leaves alone a reservation the host has already finished', async () => {
    const calls = api([bill(112000, 112000)], 'COMPLETED')
    view(session('v1'))

    await waitFor(async () => expect(await button()).toBeEnabled())
    await userEvent.click(await button())

    await waitFor(() => expect(screen.getByTestId('path')).not.toHaveTextContent('sto'))
    expect(calls.some((c) => c.url === '/reservations/v1/complete')).toBe(false)
  })
})
