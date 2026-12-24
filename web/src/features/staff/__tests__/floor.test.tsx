import { screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { describe, expect, it, vi } from 'vitest'
import { decode } from '@/api/decode'
import { ReservationSchema } from '@/api/gen/reservario/reservation/v1/reservation_service_pb.js'
import Floor from '../Floor'
import { NoBill } from '../NoBill'
import { ReservationSheet } from '../ReservationSheet'
import { WalkInSheet } from '../TableSheets'
import { formatTime } from '@/lib/format'
import { fakeApi } from '@/test/api'
import { hoursFromNow, problem, RESTAURANT } from '@/test/data'
import { renderHere, renderWhile } from '@/test/render'

const booking = (inHours: number, more: object = {}) => ({
  id: { value: `in-${inHours}` },
  contactName: 'Ana',
  status: 'CONFIRMED',
  source: 'WEB',
  partySize: 2,
  businessDate: { year: 2026, month: 9, day: 12 },
  seatingAt: hoursFromNow(inHours),
  endsAt: hoursFromNow(inHours + 2),
  ...more,
})

const api = (reservations: object[] = [], sessions: object[] = []) =>
  fakeApi({
    'GET /restaurants/r1/days': () => ({ days: [] }),
    'GET /restaurants/r1/floor-plan': () => ({ areas: [], tables: [] }),
    'GET /restaurants/r1/day-grid': () => ({ units: [] }),
    'GET /restaurants/r1/reservations': () => ({ reservations }),
    'GET /restaurants/r1/sessions': () => ({ sessions }),
  })

const clock = (instant: string) => formatTime(instant, RESTAURANT.timezone)

describe('who is still to come', () => {
  it('is nobody only when nobody is', async () => {
    api()
    renderHere(<Floor />)

    expect(await screen.findByText('Danas se više niko ne očekuje.')).toBeInTheDocument()
  })

  it('says when, if it is not soon', async () => {
    const [later, sooner] = [booking(7), booking(5)]
    api([later, sooner])
    renderHere(<Floor />)

    expect(await screen.findByText(`Naredna tri sata niko. Sledeći dolazak: ${clock(sooner.seatingAt)}.`)).toBeInTheDocument()
  })
})

describe('the floor while changes are not coming through', () => {
  it('does not say it is live', async () => {
    api()
    renderWhile('delayed', <Floor />)

    expect(await screen.findByText(/Izmene kasne/)).toBeInTheDocument()
    expect(screen.queryByText(/Uživo/)).toBeNull()
  })

  it('says why a party has no bill yet', async () => {
    const party = decode(ReservationSchema, booking(0, { status: 'SEATED' }))
    api()
    renderWhile('delayed', <NoBill party={party} />, 'order:create')

    expect(await screen.findByText(/račun za ovu družinu još nije otvorio/)).toBeInTheDocument()
  })

  it('has nothing to explain when the bill is there', async () => {
    const party = decode(ReservationSchema, booking(0, { status: 'SEATED' }))
    const calls = api([], [{ id: { value: 's1' }, reservationId: party.id }])
    renderHere(<NoBill party={party} />, 'order:create')

    await expect.poll(() => calls.length).toBe(1)
    expect(screen.queryByRole('status', { name: '' })?.textContent ?? '').not.toMatch(/računa/)
  })
})

it('a party that came early is shown for as long as the table is theirs', () => {
  const seatedAt = hoursFromNow(-1)
  const heldUntil = hoursFromNow(1)
  api()
  renderHere(
    <ReservationSheet reservation={decode(ReservationSchema, booking(3, { status: 'SEATED', seatedAt, heldUntil }))} onClose={() => undefined} />,
  )

  expect(screen.getByText(`Za stolom su od ${clock(seatedAt)}, a sto je njihov do ${clock(heldUntil)}`)).toBeInTheDocument()
})

describe('seating people without a booking', () => {
  it('goes to their bill, even when the first look for it fails', async () => {
    let looks = 0
    fakeApi({
      'POST /restaurants/r1/walk-ins': () => ({ id: { value: 'party' }, status: 'SEATED' }),
      'GET /restaurants/r1/sessions': () =>
        ++looks === 1 ? problem(503, 'UNAVAILABLE', 'Sačekajte') : { sessions: [{ id: { value: 'bill' }, reservationId: { value: 'party' } }] },
    })
    const onSeated = vi.fn()
    renderHere(<WalkInSheet units={[]} onClose={() => {}} onSeated={onSeated} />, 'order:create')
    await userEvent.click(screen.getByRole('button', { name: /^Smesti/ }))

    await waitFor(() => expect(onSeated).toHaveBeenCalledWith('bill'), { timeout: 3000 })
  })
})
