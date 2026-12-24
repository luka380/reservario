import { screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { describe, expect, it } from 'vitest'
import { decode } from '@/api/decode'
import { TableSessionSchema } from '@/api/gen/reservario/ordering/v1/order_service_pb.js'
import { ReceiptSchema } from '@/api/gen/reservario/ordering/v1/billing_service_pb.js'
import { Bills } from '../Bills'
import { OrderMenu } from '../OrderMenu'
import { PrintedReceipt, type ReceiptDocument } from '../ReceiptSheet'
import { http } from '@/api/client'
import { useAction } from '@/routes/here'
import { fakeApi } from '@/test/api'
import { problem, rsd } from '@/test/data'
import { renderHere } from '@/test/render'

const LINES = [
  { id: { value: 'soup' }, itemName: 'Čorba', quantity: '2.000', unitPrice: rsd(300), lineTotal: rsd(600), status: 'SERVED', courseNo: 1 },
  { id: { value: 'fish' }, itemName: 'Pastrmka', quantity: '1.000', unitPrice: rsd(900), lineTotal: rsd(900), status: 'SERVED', courseNo: 1 },
]
const session = decode(TableSessionSchema, { id: { value: 's1' }, status: 'OPEN', orders: [{ lines: LINES }] })

const bill = (more: object = {}) => ({
  id: { value: 'bill-1' },
  billNo: 1,
  status: 'OPEN',
  subtotal: rsd(1500),
  total: rsd(1500),
  paid: rsd(0),
  lines: LINES.map((line) => ({ orderLineId: line.id, itemName: line.itemName, quantityShare: line.quantity, lineTotal: line.lineTotal })),
  ...more,
})

const CASHIER = ['payment:take', 'bill:split', 'receipt:issue']

/** Money as text has a hard space in it that a test should not have to spell. */
const amount = (text: string) => (_: string, element: Element | null) => element?.childElementCount === 0 && element.textContent?.replace(/\s/g, ' ') === text

describe('taking a payment', () => {
  function api(routes: Record<string, (body: unknown) => unknown>) {
    let paid = 0
    return fakeApi({
      'GET /restaurants/r1/sessions/s1/bills': () => ({ bills: [bill(paid > 0 ? { paid: rsd(paid), payments: [{ id: { value: 'p1' }, method: 'CASH', amount: rsd(paid) }] } : {})] }),
      'POST /restaurants/r1/bills/bill-1/payments': (body) => {
        paid = Number((body as { amount: { amountMinor: string } }).amount.amountMinor) / 100
        return bill({ paid: rsd(paid) })
      },
      ...routes,
    })
  }

  it('can be for a part of the bill, and says what is left', async () => {
    const calls = api({})
    renderHere(<Bills session={session} />, ...CASHIER)
    await userEvent.click(await screen.findByRole('button', { name: 'Naplati' }))

    const charge = screen.getByLabelText(/Naplaćuje se/)
    expect(charge).toHaveValue('1500')
    await userEvent.clear(charge)
    await userEvent.type(charge, '500')
    await userEvent.type(screen.getByLabelText(/Gost je dao/), '1000')
    expect(screen.getByText('Kusur').parentElement).toHaveTextContent('500,00 RSD')
    await userEvent.click(screen.getByRole('button', { name: /Naplati 500,00/ }))

    expect(await screen.findByText(amount('1.000,00 RSD'))).toBeInTheDocument()
    expect(calls.find((call) => call.method === 'POST')?.body).toMatchObject({ method: 'CASH', amount: rsd(500), tendered: rsd(1000) })
  })

  it('cannot charge more than is owed, or take less than it charges', async () => {
    api({})
    renderHere(<Bills session={session} />, ...CASHIER)
    await userEvent.click(await screen.findByRole('button', { name: 'Naplati' }))
    const dialog = within(screen.getByRole('dialog'))
    const press = () => dialog.getByRole('button', { name: /^Naplati/ })

    await userEvent.type(dialog.getByLabelText(/Gost je dao/), '100')
    expect(press()).toBeDisabled()
    await userEvent.clear(dialog.getByLabelText(/Gost je dao/))
    expect(press()).toBeEnabled()
    await userEvent.type(dialog.getByLabelText(/Naplaćuje se/), '0')
    expect(press()).toBeDisabled()
  })

  it('shows why the server refused it', async () => {
    api({ 'POST /restaurants/r1/bills/bill-1/payments': () => problem(409, 'CONFLICT', 'Račun je već plaćen') })
    renderHere(<Bills session={session} />, ...CASHIER)
    await userEvent.click(await screen.findByRole('button', { name: 'Naplati' }))
    await userEvent.click(within(screen.getByRole('dialog')).getByRole('button', { name: /^Naplati/ }))

    expect(await screen.findByRole('alert')).toHaveTextContent('Račun je već plaćen')
  })

  it('takes a refused split off the screen once something else has worked', async () => {
    api({ 'POST /restaurants/r1/sessions/s1/bills/split': () => problem(409, 'CONFLICT', 'Samo neki od računa imaju popust.') })
    renderHere(<Bills session={session} />, ...CASHIER)
    await userEvent.click(await screen.findByRole('button', { name: 'Podeli račun' }))
    await userEvent.click(within(screen.getByRole('dialog')).getAllByRole('button', { name: 'Podeli račun' }).at(-1)!)
    expect(await screen.findByText('Samo neki od računa imaju popust.')).toBeInTheDocument()

    await userEvent.click(screen.getByRole('button', { name: 'Naplati' }))
    await userEvent.click(screen.getByRole('button', { name: /^Naplati 1/ }))

    await waitFor(() => expect(screen.queryByText('Samo neki od računa imaju popust.')).toBeNull())
    await waitFor(() => expect(screen.getAllByRole('button', { name: /Podeli račun/ })[0]).toHaveAttribute('title', expect.stringMatching(/već primljena uplata/)))
  })

  it('keeps its answer when it works at the second attempt', async () => {
    let attempts = 0
    fakeApi({ 'POST /ask': () => (++attempts === 1 ? problem(409, 'CONFLICT', 'Još ne') : { answer: 42 }) })
    function Ask() {
      const ask = useAction(() => http.post<{ answer: number }>('/ask'), { stale: [] })
      return (
        <button type="button" onClick={() => ask.mutate()}>
          {ask.isError ? 'odbijeno' : (ask.data?.data.answer ?? 'pitaj')}
        </button>
      )
    }
    renderHere(<Ask />)
    await userEvent.click(screen.getByRole('button'))
    await userEvent.click(await screen.findByText('odbijeno'))

    expect(await screen.findByText('42')).toBeInTheDocument()
  })

  it('is not offered to somebody who may not', async () => {
    api({})
    renderHere(<Bills session={session} />)

    expect(await screen.findByRole('button', { name: /Naplati/ })).toBeDisabled()
    expect(screen.getByRole('button', { name: /Popust/ })).toHaveAttribute('title', 'Popust odobrava menadžer.')
  })
})

describe('splitting a bill by item', () => {
  it('shares out two of the same dish one by one', async () => {
    const calls = fakeApi({
      'GET /restaurants/r1/sessions/s1/bills': () => ({ bills: [bill()] }),
      'POST /restaurants/r1/sessions/s1/bills/split': () => ({ bills: [bill()] }),
    })
    renderHere(<Bills session={session} />, ...CASHIER)
    await userEvent.click(await screen.findByRole('button', { name: 'Podeli račun' }))
    await userEvent.click(screen.getByRole('tab', { name: 'Po stavkama' }))

    const soups = screen.getAllByRole('group', { name: 'Čorba' })
    expect(soups).toHaveLength(2)
    const split = within(screen.getByRole('dialog')).getAllByRole('button', { name: /Podeli račun/ }).at(-1)!
    expect(split).toBeDisabled()
    await userEvent.click(within(soups[1]!).getByRole('button', { name: 'Račun 2' }))
    await userEvent.click(split)

    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull())
    expect(calls.find((call) => call.method === 'POST')?.body).toEqual({
      mode: 'BY_ITEM',
      assignments: [
        { billNo: 1, orderLineId: { value: 'soup' }, quantityShare: '1' },
        { billNo: 2, orderLineId: { value: 'soup' }, quantityShare: '1' },
        { billNo: 1, orderLineId: { value: 'fish' }, quantityShare: '1' },
      ],
    })
  })
})

describe('taking an order', () => {
  const STEAK = {
    id: { value: 'steak' },
    name: 'Biftek',
    price: rsd(1800),
    available: true,
    modifierGroups: [
      {
        id: { value: 'done' },
        name: 'Pečenje',
        minSelect: 1,
        maxSelect: 1,
        options: [
          { id: { value: 'rare' }, name: 'Krvavo', priceDelta: rsd(0) },
          { id: { value: 'sauce' }, name: 'Sa sosom', priceDelta: rsd(200) },
        ],
      },
    ],
  }
  const COFFEE = { id: { value: 'coffee' }, name: 'Kafa', price: rsd(180), available: true }
  const api = () =>
    fakeApi({
      'GET /restaurants/r1/menu': () => ({
        sections: [{ id: { value: 'sec' }, name: 'Sve', items: [STEAK, COFFEE, { id: { value: 'cake' }, name: 'Torta', available: false }] }],
      }),
      'POST /restaurants/r1/sessions/s1/lines': () => ({ id: { value: 's1' } }),
      'POST /restaurants/r1/menu/items/coffee/availability': () => ({ ...COFFEE, available: false }),
    })

  it('sends everything chosen at once, with the choices a dish needs', async () => {
    const calls = api()
    renderHere(<OrderMenu sessionId="s1" onAdded={() => undefined} />, 'order:create')

    await userEvent.click(await screen.findByRole('button', { name: /Kafa/ }))
    await userEvent.click(screen.getByRole('button', { name: /Kafa.*180/ }))
    await userEvent.click(screen.getByRole('button', { name: /Biftek/ }))
    const dish = within(screen.getByRole('dialog', { name: 'Biftek' }))
    expect(dish.getByRole('button', { name: /^Dodaj/ })).toBeDisabled()
    await userEvent.click(dish.getByRole('button', { name: /Sa sosom/ }))
    await userEvent.click(dish.getByRole('button', { name: /^Dodaj · 2.000,00/ }))
    await userEvent.click(screen.getByRole('button', { name: 'Dodaj u porudžbinu (3)' }))

    await waitFor(() => expect(screen.queryByRole('button', { name: /Dodaj u porudžbinu/ })).toBeNull())
    expect(calls.find((call) => call.method === 'POST')?.body).toMatchObject({
      lines: [
        { menuItemId: { value: 'coffee' }, quantity: '2' },
        { menuItemId: { value: 'steak' }, quantity: '1', modifierOptionIds: [{ value: 'sauce' }] },
      ],
    })
  })

  it('does not sell what has run out, and lets whoever serves say what has', async () => {
    const calls = api()
    renderHere(<OrderMenu sessionId="s1" onAdded={() => undefined} />, 'order:create', 'order:modify')

    expect(await screen.findByRole('button', { name: /Torta/ })).toBeDisabled()
    await userEvent.click(screen.getByRole('button', { name: 'Označi šta je nestalo' }))
    await userEvent.click(screen.getByRole('button', { name: /Kafa/ }))

    await waitFor(() => expect(calls.find((call) => call.url.endsWith('/availability'))?.params).toEqual({ available: false }))
    expect(screen.queryByText(/Dodaj u porudžbinu/)).toBeNull()
  })
})

describe('a printed receipt', () => {
  const doc: ReceiptDocument = {
    restaurant: { name: 'Bistro Kej', address: 'Kej 5', city: 'Novi Sad' },
    receiptNumber: '2026-000042',
    issuedAt: '2026-09-12T20:15:00Z',
    timezone: 'Europe/Belgrade',
    currency: 'EUR',
    tables: ['S1', 'S2'],
    guestCount: 3,
    lines: [{ name: 'Kafa', quantity: '2.000', unitPrice: '2.50', taxPercent: '20', lineTotal: '5.00', modifiers: ['Mleko'] }],
    subtotal: '3.75',
    discountTotal: '0.50',
    taxTotal: '0.75',
    serviceCharge: '0.00',
    total: '4.50',
    payments: [{ method: 'CASH', amount: '4.50', tendered: '5.00', change: '0.50' }],
    discounts: [{ kind: 'PERCENT', value: '10.00', reason: 'Stalni gost', item: null }],
  }

  it('says what its stored document says, in the restaurant’s time and money', () => {
    renderHere(<PrintedReceipt receipt={decode(ReceiptSchema, { documentJson: JSON.stringify(doc), reprintCount: 1 })} />)

    const receipt = screen.getByRole('article', { name: 'Račun 2026-000042' })
    for (const text of ['Bistro Kej', 'Kej 5', 'S1 + S2', '22:15', 'Kafa + Mleko', '−10% Stalni gost', 'KOPIJA 1', 'Ovo nije fiskalni račun.']) {
      expect(receipt).toHaveTextContent(text)
    }
    // Before the discount and with the tax in it, as the dishes above it are.
    expect(within(receipt).getByText('Međuzbir').parentElement).toHaveTextContent('5,00 EUR')
    expect(within(receipt).getByText('Ukupno').parentElement).toHaveTextContent('4,50 EUR')
    expect(within(receipt).getByText('Gotovina').parentElement).toHaveTextContent('5,00 EUR')
    expect(within(receipt).getByText('Kusur').parentElement).toHaveTextContent('0,50 EUR')
  })
})
