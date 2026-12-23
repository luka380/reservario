import { screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { Route, Routes } from 'react-router-dom'
import { beforeEach, describe, expect, it } from 'vitest'
import TableSession from '../TableSession'
import { fakeApi } from '@/test/api'
import { renderAt, signInAs } from '@/test/render'

const SERVER = ['reservation:read', 'order:create', 'order:modify', 'payment:take', 'receipt:issue']
const MANAGER = [...SERVER, 'discount:apply', 'reservation:assign', 'order:void']
const PATH = '/restaurants/r1/sessions/s1'
const money = (amountMinor: number) => ({ amountMinor: String(amountMinor), currency: 'RSD' })

const unit = (id: string) => ({ id: { value: id }, label: 'whole', seats: 4, status: 'ACTIVE' })
const table = (label: string) => ({
  id: { value: `t-${label}` },
  label,
  status: 'ACTIVE',
  units: [unit(`u-${label}`)],
})

/** One seated table, S1. S2 is free, S3 has a bill running and B1 is blocked for the evening. */
function api(permissions: string[], { reservationId = '', lineStatus = 'FIRED', total = 98000 } = {}) {
  const session = {
    id: { value: 's1' },
    status: 'OPEN',
    tableLabels: ['S1'],
    tableUnitIds: [{ value: 'u-S1' }],
    runningTotal: money(98000),
    ...(reservationId ? { reservationId: { value: reservationId } } : {}),
    orders: [
      {
        id: { value: 'o1' },
        lines: [
          { id: { value: 'l1' }, itemName: 'Ćevapi', quantity: '1', courseNo: 1, status: lineStatus, lineTotal: money(98000) },
        ],
      },
    ],
  }
  const bill = { id: { value: 'b1' }, billNo: 1, status: 'OPEN', total: money(total), paid: money(0) }
  const hour = (offset: number) => new Date(Date.now() + offset * 3_600_000).toISOString()

  return fakeApi({
    'GET /restaurants/tri-sesira': () => ({ id: { value: 'r1' }, slug: 'tri-sesira' }),
    'GET /me/permissions': () => ({ restaurantId: 'r1', roles: [], permissions }),
    'GET /restaurants/r1/menu': () => ({ sections: [] }),
    [`GET ${PATH}`]: () => session,
    [`GET ${PATH}/bills`]: () => ({ bills: [bill] }),
    'GET /restaurants/r1/floor-plan': () => ({ tables: ['S1', 'S2', 'S3', 'B1'].map(table) }),
    'GET /restaurants/r1/sessions': () => ({
      sessions: [session, { id: { value: 's3' }, status: 'OPEN', tableUnitIds: [{ value: 'u-S3' }] }],
    }),
    'GET /restaurants/r1/day-grid': () => ({
      units: [{ tableUnitId: { value: 'u-B1' }, busy: [{ kind: 'BLOCK', from: hour(-1), to: hour(3) }] }],
    }),
    [`POST ${PATH}/lines/l1/serve`]: () => session,
    [`POST ${PATH}/bills/b1/discount`]: () => bill,
    [`POST ${PATH}/move`]: () => session,
    'POST /reservations/v1/tables': () => ({ id: { value: 'v1' } }),
  })
}

const open = () =>
  renderAt(
    '/sala/tri-sesira/sto/s1',
    <Routes>
      <Route path="/sala/:slug/sto/:sessionId" element={<TableSession />} />
    </Routes>,
  )
const button = (name: string) => screen.findByRole('button', { name })
const posts = (calls: ReturnType<typeof api>) =>
  calls.filter((c) => c.method === 'POST').map(({ url, body }) => ({ url, body }))

beforeEach(() => signInAs({ restaurantId: 'r1', roles: ['SERVER'] }))

describe('serving a line', () => {
  it('tells the kitchen side it has gone out', async () => {
    const calls = api(SERVER)
    open()

    await waitFor(async () => expect(await button('Servirano')).toBeEnabled())
    await userEvent.click(await button('Servirano'))

    await waitFor(() => expect(posts(calls).map((c) => c.url)).toEqual([`${PATH}/lines/l1/serve`]))
  })

  it('is not offered again once it has', async () => {
    api(SERVER, { lineStatus: 'SERVED' })
    open()

    expect(await screen.findByText('Servirano')).toBeInTheDocument()
    expect(screen.queryByRole('button', { name: 'Servirano' })).toBeNull()
  })
})

describe('a discount', () => {
  it('is refused to a server, who is told why', async () => {
    api(SERVER)
    open()

    await waitFor(async () =>
      expect(await button('Popust')).toHaveAttribute('title', 'Za popust je potrebno ovlašćenje menadžera'),
    )
    expect(await button('Popust')).toBeDisabled()
  })

  it('needs an amount and a reason before it can be given', async () => {
    const calls = api(MANAGER)
    open()

    await waitFor(async () => expect(await button('Popust')).toBeEnabled())
    await userEvent.click(await button('Popust'))
    const sheet = within(screen.getByRole('dialog', { name: 'Popust' }))
    const confirm = sheet.getByRole('button', { name: 'Potvrdi' })

    await userEvent.type(sheet.getByLabelText('Vrednost'), '10')
    expect(confirm).toBeDisabled()
    await userEvent.type(sheet.getByLabelText('Razlog popusta'), 'Dugo čekanje')
    await userEvent.click(confirm)

    await waitFor(() =>
      expect(posts(calls)).toEqual([
        { url: `${PATH}/bills/b1/discount`, body: { kind: 'PERCENT', value: '10', reason: 'Dugo čekanje' } },
      ]),
    )
  })

  it('cannot be more than the whole bill', async () => {
    api(MANAGER)
    open()

    await waitFor(async () => expect(await button('Popust')).toBeEnabled())
    await userEvent.click(await button('Popust'))
    const sheet = within(screen.getByRole('dialog', { name: 'Popust' }))
    await userEvent.type(sheet.getByLabelText('Razlog popusta'), 'Greška')
    await userEvent.type(sheet.getByLabelText('Vrednost'), '120')

    expect(sheet.getByRole('button', { name: 'Potvrdi' })).toBeDisabled()
  })
})

describe('moving a party', () => {
  const chooseS2 = async () => {
    await waitFor(async () => expect(await button('Premesti')).toBeEnabled())
    await userEvent.click(await button('Premesti'))
    const sheet = within(screen.getByRole('dialog', { name: 'Premesti' }))
    // Its own table to give up, and the one free table; not the occupied or the blocked one.
    await waitFor(() => expect(sheet.getAllByRole('button', { pressed: false })).toHaveLength(1))
    await userEvent.click(sheet.getByRole('button', { name: /S1/ }))
    await userEvent.click(sheet.getByRole('button', { name: /S2/ }))
    await userEvent.click(sheet.getByRole('button', { name: 'Potvrdi' }))
  }

  it('takes the bill along to a free table', async () => {
    const calls = api(SERVER)
    open()
    await chooseS2()

    await waitFor(() =>
      expect(posts(calls)).toEqual([
        { url: `${PATH}/move`, body: { tableUnitIds: [{ value: 'u-S2' }], tableLabels: ['S2'] } },
      ]),
    )
  })

  it('moves the reservation first, so the database can refuse a table that is taken', async () => {
    const calls = api(MANAGER, { reservationId: 'v1' })
    open()
    await chooseS2()

    await waitFor(() =>
      expect(posts(calls).map((c) => c.url)).toEqual(['/reservations/v1/tables', `${PATH}/move`]),
    )
  })

  it('needs somebody who may reassign tables when the party has a booking', async () => {
    api(SERVER, { reservationId: 'v1' })
    open()

    await waitFor(async () => expect(await button('Premesti')).toHaveAttribute('title'))
    expect(await button('Premesti')).toBeDisabled()
  })
})

describe('paying', () => {
  it('waits until there is something to pay', async () => {
    api(SERVER, { total: 0 })
    open()

    expect(await button('Naplati')).toBeDisabled()
  })
})
