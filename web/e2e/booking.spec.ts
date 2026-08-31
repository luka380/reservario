import { expect, test } from './fixtures'
import { ACCOUNTS, SLUG } from './accounts'
import { businessDate, expectSignedIn } from './helpers'

const API = 'http://localhost:8080/api'

/**
 * Books straight against the API, as another device in the building would.
 *
 * Takes a time the server actually offers rather than inventing one. "Now plus forty
 * minutes" fails outside service hours, which is the restaurant being right and the test
 * being wrong — and it made the suite pass or fail depending on the hour it was run.
 */
async function bookElsewhere(request: import('@playwright/test').APIRequestContext) {
  const session = await request.post(`${API}/auth/login`, { data: ACCOUNTS.guest })
  const { accessToken } = await session.json()
  const id = await restaurantId(request)

  // Tomorrow: booking into today only works while the restaurant is still serving, and the
  // suite has to pass at midnight as well as at noon.
  const iso = businessDate(1)
  const [year, month, day] = iso.split('-').map(Number)
  const date = { year: year!, month: month!, day: day! }

  const offers = await request.get(
    `${API}/restaurants/${id}/availability?date=${iso}&partySize=2`,
  )
  const available = (await offers.json()).offers ?? []
  if (available.length === 0) return null

  return request.post(`${API}/restaurants/${id}/reservations`, {
    headers: { Authorization: `Bearer ${accessToken}`, 'Idempotency-Key': crypto.randomUUID() },
    data: {
      date,
      seatingAt: available[available.length - 1].seatingAt,
      partySize: 2,
      contactName: 'Uživo Provera',
      contactPhone: '+381641110099',
      source: 'WEB',
    },
  })
}

async function restaurantId(request: import('@playwright/test').APIRequestContext) {
  const response = await request.get(`${API}/restaurants/${SLUG}`)
  return (await response.json()).id.value
}

/**
 * A booking made anywhere reaches a screen that is already open.
 *
 * The claim this phase rests on. The booking travels from the API through the reservation
 * service, its outbox, Kafka, the gateway's stream and into a floor nobody touched.
 */
test('a booking made elsewhere appears on the floor without a refresh', async ({ as, request }) => {
  // The day list rather than the floor's three-hour rail: the rail only shows what is
  // arriving shortly, so asserting on it would tie the test to the hour it runs.
  const staff = await as('host')
  await staff.goto(`/sala/${SLUG}/rezervacije`)
  await expectSignedIn(staff)
  await staff.getByRole('textbox').first().fill(businessDate(1))

  const rows = staff.getByText(/Potvrđena/)
  const before = await rows.count()

  const created = await bookElsewhere(request)
  test.skip(created === null, 'nothing on offer tomorrow')
  expect(created!.ok(), await created!.text()).toBeTruthy()

  await expect(async () => {
    expect(await rows.count()).toBeGreaterThan(before)
  }).toPass({ timeout: 25_000 })
  // first(): earlier runs of this suite leave their own bookings on that day.
  await expect(staff.getByText('Uživo Provera').first()).toBeVisible()
})

/** And a guest can do it through the site, with a hold to protect the table meanwhile. */
test('a guest books through the site, with the table held while they type', async ({ as }) => {
  const guest = await as('guest')
  await guest.goto(`/r/${SLUG}/rezervacija`)
  await expectSignedIn(guest)

  // A day of its own. Tests that share one compete for the same tables, and a failure then
  // says which test ran first rather than whether booking works.
  await guest.getByLabel('Datum').fill(businessDate(3))
  await guest.getByRole('button', { name: '2', exact: true }).click()
  await guest.getByRole('button', { name: 'Dalje' }).click()
  await expect(guest.getByRole('heading', { name: 'Izaberite vreme' })).toBeVisible()

  const times = guest.getByRole('button').filter({ hasText: /^\d{2}:\d{2}$/ })
  await expect(times.first()).toBeVisible()

  // Try times until one holds. Repeated runs fill the evening up, and a guest whose first
  // choice has just gone does exactly this; the claim worth asserting is that a table can
  // be booked, not that one particular minute is free.
  const countdown = guest.getByText(/Termin je rezervisan za vas još \d+ s/)
  for (let i = 0; i < 5 && !(await countdown.isVisible().catch(() => false)); i++) {
    await times.nth(i).click({ timeout: 10_000 }).catch(() => undefined)
    await countdown.waitFor({ state: 'visible', timeout: 8_000 }).catch(() => undefined)
  }
  await expect(countdown).toBeVisible()

  await guest.getByLabel('Ime i prezime').fill('Jovana Ristić')
  await guest.getByLabel('Telefon').fill('+381641239876')
  await guest.getByRole('button', { name: 'Potvrdi rezervaciju' }).click()

  await expect(
    guest.getByRole('heading', { name: 'Rezervacija je potvrđena' }),
    await guest.locator('main').innerText(),
  ).toBeVisible()
  await expect(guest.getByText(/RSV-/)).toBeVisible()
})

test('a guest can find their own booking by its code', async ({ as }) => {
  const page = await as('guest')
  await page.goto('/moje-rezervacije')
  await expectSignedIn(page)

  const first = page.getByText(/RSV-/).first()
  await expect(first).toBeVisible()
  await first.click()

  await expect(page.getByText('Šifra rezervacije')).toBeVisible()
  await expect(page.getByText(/Potvrđena|Za stolom|Otkazana|Završena/)).toBeVisible()
})

test('the booking grid shows both services, each time once', async ({ as }) => {
  const page = await as('guest')
  await page.goto(`/r/${SLUG}/rezervacija`)
  await page.getByLabel('Datum').fill(businessDate(5))
  await page.getByRole('button', { name: '2', exact: true }).click()
  await page.getByRole('button', { name: 'Dalje' }).click()

  // Lunch and dinner are separate headings — the whole day is bookable, not just its start.
  await expect(page.getByRole('heading', { name: 'Ručak' })).toBeVisible()
  await expect(page.getByRole('heading', { name: 'Večera' })).toBeVisible()

  const labels = await page
    .getByRole('button')
    .filter({ hasText: /^\d{2}:\d{2}$/ })
    .allInnerTexts()

  expect(labels.length).toBeGreaterThan(10)
  // One chip per time: the server offers a table each, and a guest is picking an hour.
  expect(new Set(labels).size).toBe(labels.length)
})
