import { screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { describe, expect, it, vi } from 'vitest'
import { CloseDaySheet } from '../CloseDaySheet'
import { fakeApi } from '@/test/api'
import { hoursFromNow } from '@/test/data'
import { renderHere } from '@/test/render'

const booking = (id: string, contactName: string, status: string) => ({
  id: { value: id },
  contactName,
  status,
  partySize: 2,
  seatingAt: hoursFromNow(2),
  endsAt: hoursFromNow(4),
})

function api() {
  return fakeApi({
    'GET /restaurants/r1/reservations': () => ({
      reservations: [booking('b1', 'Ana', 'CONFIRMED'), booking('b2', 'Marko', 'CANCELLED'), booking('b3', 'Jovana', 'CONFIRMED')],
    }),
    'POST /reservations/b1/cancel': () => booking('b1', 'Ana', 'CANCELLED'),
    'POST /reservations/b3/cancel': () => booking('b3', 'Jovana', 'CANCELLED'),
  })
}

describe('closing a day', () => {
  it('shows who is still expected, closes first and then cancels them', async () => {
    const calls = api()
    const close = vi.fn(() => Promise.resolve())
    const onClose = vi.fn()
    renderHere(<CloseDaySheet date="2026-09-12" close={close} onClose={onClose} />, 'reservation:cancel')

    expect(await screen.findByText('Još se očekuju 2 rezervacije')).toBeInTheDocument()
    expect(screen.queryByText(/Marko/)).toBeNull()
    await userEvent.type(screen.getByLabelText(/Razlog/), 'Nestalo je struje')
    await userEvent.click(screen.getByRole('button', { name: 'Zatvori za ovaj dan' }))

    await waitFor(() => expect(onClose).toHaveBeenCalled())
    expect(close).toHaveBeenCalledWith('Nestalo je struje')
    const cancelled = calls.filter((call) => call.method === 'POST')
    expect(cancelled.map((call) => call.url)).toEqual(['/reservations/b1/cancel', '/reservations/b3/cancel'])
    expect(cancelled[0]?.body).toMatchObject({ reason: 'Nestalo je struje' })
  })

  it('leaves the bookings to somebody who may cancel them', async () => {
    const calls = api()
    const onClose = vi.fn()
    renderHere(<CloseDaySheet date="2026-09-12" close={() => Promise.resolve()} onClose={onClose} />)

    expect(await screen.findByText(/Otkazati ih može domaćin/)).toBeInTheDocument()
    await userEvent.click(screen.getByRole('button', { name: 'Zatvori za ovaj dan' }))

    await waitFor(() => expect(onClose).toHaveBeenCalled())
    expect(calls.some((call) => call.method === 'POST')).toBe(false)
  })
})
