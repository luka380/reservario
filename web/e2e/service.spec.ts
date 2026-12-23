import { expect, test } from './fixtures'
import { SLUG } from './accounts'
import { bookThroughApi, businessDate, expectSignedIn } from './helpers'

/**
 * A server takes an order and settles the bill.
 *
 * Runs on a tablet-sized viewport because that is the device this screen was designed for,
 * and a till that needs a mouse is a till nobody uses.
 */
test('a server orders with a required modifier and the bill adds up', async ({ as }) => {
  const page = await as('server')
  await page.goto(`/sala/${SLUG}`)
  await expectSignedIn(page)

  const free = page.locator('button[data-state="FREE"]').first()
  await expect(free).toBeVisible()
  await free.click()
  // The floor refetches on every live event, so confirm the selection took before acting
  // on it rather than racing a re-render.
  await expect(page.getByText(/Izabrano: [1-9]/)).toBeVisible()
  await page.getByRole('button', { name: /Gost bez najave|Otvori račun/ }).click()

  await expect(page.getByRole('heading', { name: 'Jelovnik' })).toBeVisible()

  // An item with a required choice cannot be added until the choice is made.
  await page.getByRole('button', { name: /Pljeskavica/ }).first().click()
  const add = page.getByRole('button', { name: 'Dodaj' })
  await expect(add).toBeDisabled()
  await page.getByRole('button', { name: 'Srednje pečeno' }).click()
  await expect(add).toBeEnabled()
  await add.click()

  await expect(page.getByText('Pljeskavica').first()).toBeVisible()

  // The order and the bill must agree. They did not: the bill was created empty when the
  // till opened and never claimed anything ordered afterwards.
  //
  // Asserted as a real amount rather than "not 0,00 RSD" — that substring appears inside
  // "1.120,00 RSD" too, so the negative form passes and fails for the wrong reasons.
  // The amount's own element: next to "#1", a bill for "0,00" reads as "#10,00".
  const bill = page.getByText('#1', { exact: true }).locator('..').locator('span')
  // `\s` rather than a literal space: Intl puts a non-breaking space before the currency,
  // and a plain one never matches it.
  await expect(bill).toContainText(/[1-9][\d.]*,\d{2}\s?RSD/)

  // Tax is inclusive: what the guest is charged already contains the PDV.
  const panel = page.getByRole('heading', { name: 'Ukupno' }).locator('../..')
  await expect(panel).toContainText('PDV')

  // Settle and close, so a second run of this suite still has a free table to sit at.
  // A test that leaves the dining room full is a test that only works once.
  await page.getByLabel('Primljeno').fill('5000')
  await page.getByRole('button', { name: 'Naplati' }).click()
  await expect(page.getByRole('button', { name: 'Izdaj račun' })).toBeVisible({ timeout: 20_000 })
  await page.getByRole('button', { name: 'Zatvori sto' }).click()
  await expect(page).toHaveURL(new RegExp(`/sala/${SLUG}$`))
})

/**
 * A walk-in, from sitting down to the table being free again.
 *
 * The last step is the one that was missing: a paid table stayed on the floor as occupied
 * until somebody ran the reset script.
 */
test('a paid table is closed and goes back to being free', async ({ as }) => {
  const page = await as('server')
  await page.goto(`/sala/${SLUG}`)
  await expectSignedIn(page)

  const free = page.locator('button[data-state="FREE"]').first()
  await expect(free).toBeVisible()
  const label = (await free.getAttribute('data-unit'))!
  await free.click()
  await expect(page.getByText(/Izabrano: 1/)).toBeVisible()
  await page.getByRole('button', { name: 'Gost bez najave' }).click()

  await page.getByRole('button', { name: /Ćevapi/ }).first().click()
  await page.getByRole('button', { name: 'Dodaj' }).click()

  // Refused while money is owed, and it says what is in the way.
  const close = page.getByRole('button', { name: 'Zatvori sto' })
  await expect(close).toBeDisabled()
  await expect(close).toHaveAttribute('title', 'Prvo naplatite sve račune')

  await page.getByRole('button', { name: 'Servirano' }).click()
  await expect(page.getByRole('button', { name: 'Servirano' })).toHaveCount(0)

  await page.getByRole('button', { name: 'Naplati' }).click()
  await expect(close).toBeEnabled({ timeout: 20_000 })
  await close.click()

  await expect(page).toHaveURL(new RegExp(`/sala/${SLUG}$`))
  await expect(page.locator(`button[data-unit="${label}"]`)).toHaveAttribute('data-state', 'FREE')
})

/** A booked party holds the table twice over, on the till and in the book. Both must let go. */
test('closing a booked table finishes the reservation too', async ({ as, request }) => {
  // The floor lists arrivals for the next three hours, so the party has to be due in them.
  const now = Date.now()
  const booked = await bookThroughApi(request, {
    as: 'host',
    date: businessDate(),
    contactName: 'Zatvaranje Provera',
    choose: (times) => times.find((time) => Date.parse(time) > now && Date.parse(time) < now + 3 * 3_600_000),
  })
  test.skip(booked === null, 'the restaurant seats nobody in the next three hours')
  expect(booked!.ok(), await booked!.text()).toBeTruthy()

  const host = await as('host')
  await host.goto(`/sala/${SLUG}`)
  await expectSignedIn(host)
  const seat = host.getByRole('button', { name: 'Posadi' }).first()
  await expect(seat).toBeVisible()

  const [seated] = await Promise.all([
    host.waitForResponse((r) => r.url().endsWith('/seat') && r.ok()),
    seat.click(),
  ])
  const { tableLabels } = (await seated.json()) as { tableLabels: string[] }
  const label = tableLabels[0]!.split(' ')[0]!

  const server = await as('server')
  await server.goto(`/sala/${SLUG}`)
  // Before any reload: one that interrupts the session being restored loses the new cookie,
  // and presenting the spent one afterwards ends the session.
  await expectSignedIn(server)
  const table = server.locator(`button[data-unit^="${label}"]`).first()
  // Seating opens the till through Kafka, a moment after the floor has turned. Until then a
  // tap only selects the table, so reload rather than leave it half-selected.
  await expect(async () => {
    await server.reload()
    await expectSignedIn(server)
    await expect(table).toHaveAttribute('data-state', 'SEATED', { timeout: 5_000 })
    await table.click()
    await expect(server).toHaveURL(/\/sto\//, { timeout: 2_000 })
  }).toPass({ timeout: 40_000 })
  // Nothing ordered, so nothing owed.
  await server.getByRole('button', { name: 'Zatvori sto' }).click()

  await expect(server).toHaveURL(new RegExp(`/sala/${SLUG}$`))
  await expect(table).not.toHaveAttribute('data-state', 'SEATED')
})

test('a manager moves a party and gives a discount', async ({ as }) => {
  const page = await as('manager')
  await page.goto(`/sala/${SLUG}`)
  await expectSignedIn(page)

  await page.locator('button[data-state="FREE"]').first().click()
  await expect(page.getByText(/Izabrano: 1/)).toBeVisible()
  await page.getByRole('button', { name: 'Gost bez najave' }).click()
  await page.getByRole('button', { name: /Ćevapi/ }).first().click()
  await page.getByRole('button', { name: 'Dodaj' }).click()

  await page.getByRole('button', { name: 'Premesti' }).click()
  const move = page.getByRole('dialog', { name: 'Premesti' })
  const from = move.getByRole('button', { pressed: true })
  const to = move.getByRole('button', { pressed: false }).first()
  await expect(to).toBeVisible()
  const target = (await to.locator('span').first().innerText()).trim()
  await from.click()
  await move.getByRole('button', { name: new RegExp(`^${target}`) }).click()
  await move.getByRole('button', { name: 'Potvrdi' }).click()
  await expect(page.getByRole('heading', { name: `Porudžbina · ${target}` })).toBeVisible()

  // 980,00 less ten percent.
  await page.getByRole('button', { name: 'Popust' }).click()
  const discount = page.getByRole('dialog', { name: 'Popust' })
  await discount.getByLabel('Vrednost').fill('10')
  await discount.getByLabel('Razlog popusta').fill('Dugo čekanje')
  await discount.getByRole('button', { name: 'Potvrdi' }).click()
  await expect(page.getByText('#1', { exact: true }).locator('..')).toContainText('882,00')

  await page.getByRole('button', { name: 'Naplati' }).click()
  await page.getByRole('button', { name: 'Zatvori sto' }).click()
  await expect(page).toHaveURL(new RegExp(`/sala/${SLUG}$`))
})

test('a server may not void a line, and is told why', async ({ as }) => {
  const page = await as('server')
  await page.goto(`/sala/${SLUG}`)
  await expectSignedIn(page)

  await page.locator('button[data-state="FREE"]').first().click()
  await expect(page.getByText(/Izabrano: 1/)).toBeVisible()
  await page.getByRole('button', { name: 'Gost bez najave' }).click()
  await page.getByRole('button', { name: /Voda/ }).first().click()
  await page.getByRole('button', { name: 'Dodaj' }).click()
  const voidButton = page.getByRole('button', { name: 'Storniraj' })

  // Disabled with a reason, not hidden: the server has to know a manager can do it.
  await expect(voidButton).toBeDisabled()
  await expect(voidButton).toHaveAttribute('title', /ovlašćenje menadžera/)

  await page.getByRole('button', { name: 'Naplati' }).click()
  await page.getByRole('button', { name: 'Zatvori sto' }).click()
  await expect(page).toHaveURL(new RegExp(`/sala/${SLUG}$`))
})

test('a manager sees the schedule preview and its diff', async ({ as }) => {
  const page = await as('manager')
  await page.goto(`/uprava/${SLUG}/raspored`)
  await expectSignedIn(page)

  await expect(page.getByRole('heading', { name: /Pregled narednih \d+ dana/ })).toBeVisible()
  // The count is what a manager needs before pressing apply.
  await expect(page.getByText(/Menja se \d+ od \d+ dana/)).toBeVisible()
  // Exact, because the plan's name also appears on every one of the sixty preview cards.
  await expect(page.getByText('Redovan raspored', { exact: true })).toBeVisible()
  // Weekday sittings and weekend free choice, from one plan.
  await expect(page.getByText('Fiksni termini').first()).toBeVisible()
  await expect(page.getByText('Slobodan izbor').first()).toBeVisible()
})

test('a server cannot reach the schedule editor', async ({ as }) => {
  const page = await as('server')
  await page.goto(`/uprava/${SLUG}/raspored`)

  await expect(page.getByText('Nemate ovlašćenje za ovu radnju.')).toBeVisible()
  // Named, so someone sent a link knows what to ask for.
  await expect(page.getByText(/schedule:write:template/)).toBeVisible()
})

test('the history reads as sentences about what happened', async ({ as }) => {
  const page = await as('manager')
  await page.goto(`/uprava/${SLUG}/istorija`)
  await expectSignedIn(page)

  await expect(page.getByText(/rezervacij|sto|račun/i).first()).toBeVisible({ timeout: 20_000 })
})
