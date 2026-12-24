import { screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { Route, Routes } from 'react-router-dom'
import { beforeEach, describe, expect, it } from 'vitest'
import BookingFlow from '../BookingFlow'
import BookingStatus from '../BookingStatus'
import MyReservations from '../MyReservations'
import { useSession } from '@/auth/session'
import { formatTime } from '@/lib/format'
import { fakeApi } from '@/test/api'
import { hoursFromNow, problem, RESTAURANT } from '@/test/data'
import { renderAt, signInAs } from '@/test/render'

const FIRST = hoursFromNow(24)
const SECOND = hoursFromNow(25)
const clock = (instant: string) => formatTime(instant, RESTAURANT.timezone)

const offer = (seatingAt: string, unit: string) => ({ seatingAt, tableUnitIds: [{ value: unit }], label: unit.toUpperCase() })

const BOOKED = {
  id: { value: 'b1' },
  code: 'RES-ABC123',
  restaurantId: { value: 'r1' },
  place: { name: RESTAURANT.name, timezone: RESTAURANT.timezone, phone: '011 324 7501', takesBookings: true },
  seatingAt: FIRST,
  endsAt: hoursFromNow(26),
  businessDate: { year: 2026, month: 9, day: 12 },
  partySize: 2,
  status: 'CONFIRMED',
  contactName: 'Ana Jovanović',
  tableLabels: ['S1'],
  version: 1,
}

function api(routes: Record<string, (body: unknown) => unknown> = {}) {
  return fakeApi({
    'GET /restaurants/tri-sesira': () => RESTAURANT,
    'GET /restaurants/r1': () => RESTAURANT,
    'GET /restaurants/r1/floor-plan': () => ({ areas: [] }),
    'GET /restaurants/r1/availability': () => ({ open: true, offers: [offer(FIRST, 's1'), offer(FIRST, 's2'), offer(SECOND, 's1')] }),
    'GET /restaurants/r1/schedule/days': () => ({ days: [] }),
    'POST /restaurants/r1/holds': () => ({ holdToken: 'hold-1', expiresInSeconds: 120 }),
    'POST /restaurants/r1/reservations': () => BOOKED,
    ...routes,
  })
}

const app = (
  <Routes>
    <Route path="/r/:slug/rezervacija" element={<BookingFlow />} />
    <Route path="/rezervacija/:code" element={<BookingStatus />} />
    <Route path="/moje-rezervacije" element={<MyReservations />} />
    <Route path="*" element={null} />
  </Routes>
)

async function fillIn() {
  await userEvent.type(await screen.findByLabelText('Ime i prezime'), 'Ana Jovanović')
  await userEvent.type(screen.getByLabelText('Telefon'), '0641234567')
}

describe('booking a table', () => {
  beforeEach(() => {
    sessionStorage.clear()
    useSession.setState({ accessToken: null, profile: null })
  })

  it('needs no account, and ends on the page of the booking', async () => {
    const calls = api({ 'POST /reservations/lookup': () => BOOKED })
    renderAt('/r/tri-sesira/rezervacija', app)

    // One button for an hour, however many tables are free then.
    await userEvent.click(await screen.findByRole('button', { name: clock(FIRST) }))
    await fillIn()
    await userEvent.click(screen.getByRole('button', { name: 'Potvrdi rezervaciju' }))

    expect(await screen.findByText('RES-ABC123')).toBeInTheDocument()
    const sent = calls.find((call) => call.url === '/restaurants/r1/reservations')?.body
    expect(sent).toMatchObject({ holdToken: 'hold-1', partySize: 2, source: 'WEB', language: 'sr', contactPhone: '0641234567' })
    // What proves the booking is theirs is what they have just typed.
    expect(calls.find((call) => call.url === '/reservations/lookup')?.body).toEqual({ code: 'RES-ABC123', contact: '0641234567' })
  })

  it('keeps the table while somebody goes to sign in', async () => {
    api()
    const first = renderAt('/r/tri-sesira/rezervacija?gostiju=4', app)
    await userEvent.click(await screen.findByRole('button', { name: clock(FIRST) }))
    await screen.findByLabelText('Ime i prezime')
    first.unmount()

    signInAs({ roles: ['CUSTOMER'] })
    renderAt('/r/tri-sesira/rezervacija?gostiju=4', app)

    expect(await screen.findByLabelText('Ime i prezime')).toHaveValue('Ana Jovanović')
    expect(screen.getByText(/4 osobe/)).toBeInTheDocument()
    expect(screen.getByRole('timer')).toHaveTextContent(/Čuvamo vam termin još 1:5\d|2:00/)
  })

  it('tells whoever was slower, and offers another time', async () => {
    api({
      'POST /restaurants/r1/reservations': () => problem(409, 'SLOT_TAKEN', 'Zauzeto', { alternatives: SECOND }),
    })
    renderAt('/r/tri-sesira/rezervacija', app)
    await userEvent.click(await screen.findByRole('button', { name: clock(FIRST) }))
    await fillIn()
    await userEvent.click(screen.getByRole('button', { name: 'Potvrdi rezervaciju' }))

    const notice = await screen.findByRole('alert')
    expect(notice).toHaveTextContent('Neko je upravo uzeo taj termin.')
    await userEvent.click(within(notice).getByRole('button', { name: clock(SECOND) }))
    expect(await screen.findByLabelText('Ime i prezime')).toHaveValue('Ana Jovanović')
    expect(screen.getByLabelText('Telefon')).toHaveValue('0641234567')
  })

  it('keeps what was typed when the table is no longer kept', async () => {
    let seconds = 3
    api({ 'POST /restaurants/r1/holds': () => ({ holdToken: 'hold-1', expiresInSeconds: seconds }) })
    renderAt('/r/tri-sesira/rezervacija', app)
    await userEvent.click(await screen.findByRole('button', { name: clock(FIRST) }))
    await fillIn()
    await userEvent.type(screen.getByLabelText(/Napomena/), 'Sto pored prozora')

    expect(await screen.findByRole('alert', {}, { timeout: 6000 })).toHaveTextContent('Izaberite')
    seconds = 120
    await userEvent.click(await screen.findByRole('button', { name: clock(SECOND) }))

    expect(await screen.findByLabelText('Ime i prezime')).toHaveValue('Ana Jovanović')
    expect(screen.getByLabelText('Telefon')).toHaveValue('0641234567')
    expect(screen.getByLabelText(/Napomena/)).toHaveValue('Sto pored prozora')
  }, 15_000)

  it('says so when the restaurant is closed that day', async () => {
    api({ 'GET /restaurants/r1/availability': () => ({ open: false }) })
    renderAt('/r/tri-sesira/rezervacija', app)

    expect(await screen.findByText('Restoran tog dana ne radi.')).toBeInTheDocument()
  })
})

describe('coming back to a booking', () => {
  beforeEach(() => {
    sessionStorage.clear()
    useSession.setState({ accessToken: null, profile: null })
  })

  it('asks for something else than the code, and shows nothing until it fits', async () => {
    const calls = api({
      'POST /reservations/lookup': (body) =>
        (body as { contact: string }).contact === '4567' ? BOOKED : problem(404, 'NOT_FOUND', 'Rezervacija nije pronađena'),
    })
    renderAt('/rezervacija/RES-ABC123', app)

    const contact = await screen.findByLabelText(/Telefon ili e-adresa/)
    expect(calls).toHaveLength(0)
    await userEvent.type(contact, '0000')
    await userEvent.click(screen.getByRole('button', { name: 'Prikaži rezervaciju' }))
    expect(await screen.findByRole('alert')).toHaveTextContent('Rezervacija nije pronađena')
    expect(screen.queryByText('Ana Jovanović')).toBeNull()

    await userEvent.clear(contact)
    await userEvent.type(contact, '4567')
    await userEvent.click(screen.getByRole('button', { name: 'Prikaži rezervaciju' }))
    expect(await screen.findByText('Ana Jovanović')).toBeInTheDocument()
  })

  it('can be changed, saying which version was on the screen', async () => {
    const calls = api({
      'GET /reservations/RES-ABC123': () => BOOKED,
      'PUT /reservations/b1': () => ({ ...BOOKED, partySize: 3, seatingAt: SECOND, version: 2 }),
    })
    signInAs({ roles: ['CUSTOMER'] })
    renderAt('/rezervacija/RES-ABC123', app)

    await userEvent.click(await screen.findByRole('button', { name: 'Promeni rezervaciju' }))
    const sheet = within(screen.getByRole('dialog'))
    const guests = sheet.getByLabelText('Broj gostiju')
    await userEvent.clear(guests)
    await userEvent.type(guests, '3')
    await userEvent.click(await sheet.findByRole('button', { name: clock(SECOND) }))
    await userEvent.click(sheet.getByRole('button', { name: 'Sačuvaj izmenu' }))

    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull())
    expect(screen.getByText('3 osobe')).toBeInTheDocument()
    expect(calls.find((call) => call.method === 'PUT')?.body).toMatchObject({ partySize: 3, expectedVersion: 1, seatingAt: SECOND })
  })

  it('says why it was cancelled', async () => {
    api({ 'GET /reservations/RES-ABC123': () => ({ ...BOOKED, status: 'CANCELLED', cancelReason: 'Pukla je cev u kuhinji' }) })
    signInAs({ roles: ['CUSTOMER'] })
    renderAt('/rezervacija/RES-ABC123', app)

    expect(await screen.findByText('Pukla je cev u kuhinji')).toBeInTheDocument()
  })

  describe('at a restaurant that has been hidden since', () => {
    const HIDDEN = { ...BOOKED, place: { ...BOOKED.place, takesBookings: false } }
    const gone = () => problem(404, 'NOT_FOUND', 'Taj restoran ne postoji ili više nije dostupan')

    it('can still be read and cancelled, but not moved', async () => {
      const calls = api({
        'GET /restaurants/r1': gone,
        'POST /reservations/lookup': () => HIDDEN,
        'POST /reservations/b1/cancel': () => ({ ...HIDDEN, status: 'CANCELLED', cancelReason: 'Restoran je zauvek zatvoren.' }),
      })
      renderAt('/rezervacija/RES-ABC123', app)
      await userEvent.type(await screen.findByLabelText(/Telefon ili e-adresa/), '4567')
      await userEvent.click(screen.getByRole('button', { name: 'Prikaži rezervaciju' }))

      expect(await screen.findByRole('heading', { name: RESTAURANT.name })).toBeInTheDocument()
      expect(screen.getByText(/pozovite 011 324 7501/)).toBeInTheDocument()
      expect(screen.queryByRole('button', { name: 'Promeni rezervaciju' })).toBeNull()
      await userEvent.click(screen.getByRole('button', { name: 'Otkaži rezervaciju' }))
      await userEvent.click(within(screen.getByRole('dialog')).getByRole('button', { name: 'Otkaži rezervaciju' }))

      expect(await screen.findByText('Restoran je zauvek zatvoren.')).toBeInTheDocument()
      expect(screen.queryByRole('link', { name: 'Rezerviši ponovo' })).toBeNull()
      expect(calls.some((call) => call.url === '/restaurants/r1')).toBe(false)
    })

    it('has its name and time in the list', async () => {
      api({ 'GET /restaurants/r1': gone, 'GET /me/reservations': () => ({ reservations: [HIDDEN] }) })
      signInAs({ roles: ['CUSTOMER'] })
      renderAt('/moje-rezervacije', app)

      const row = await screen.findByRole('link', { name: /RES-ABC123/ })
      expect(row).toHaveTextContent(RESTAURANT.name)
      expect(row).toHaveTextContent(clock(FIRST))
    })
  })

  it('is cancelled only after asking', async () => {
    const calls = api({
      'GET /reservations/RES-ABC123': () => BOOKED,
      'POST /reservations/b1/cancel': () => ({ ...BOOKED, status: 'CANCELLED' }),
    })
    signInAs({ roles: ['CUSTOMER'] })
    renderAt('/rezervacija/RES-ABC123', app)

    await userEvent.click(await screen.findByRole('button', { name: 'Otkaži rezervaciju' }))
    expect(calls.some((call) => call.method === 'POST')).toBe(false)
    await userEvent.click(within(screen.getByRole('dialog')).getByRole('button', { name: 'Otkaži rezervaciju' }))

    expect(await screen.findByText('Otkazana')).toBeInTheDocument()
    expect(screen.queryByRole('button', { name: 'Promeni rezervaciju' })).toBeNull()
  })
})
