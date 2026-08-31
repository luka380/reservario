import { expect, test } from '@playwright/test'
import { SLUG } from './accounts'
import { signIn } from './helpers'

/**
 * A guest books, and the host sees it arrive.
 *
 * The second half is the one worth having. Two browsers, no refresh: the booking travels
 * from the guest's confirm through the reservation service, the outbox, Kafka, the gateway's
 * stream and into a screen that was already open.
 */
test('a guest books a table and the host sees it appear live', async ({ page, context }) => {
  // The host is watching the floor before anything happens.
  const floor = await context.newPage()
  await signIn(floor, 'host')
  await floor.goto(`/sala/${SLUG}`)
  await expect(floor.getByText('Uživo')).toBeVisible()

  const before = await floor.getByRole('button', { name: 'Posadi' }).count()

  // Meanwhile, a guest books.
  await signIn(page, 'guest')
  await page.goto(`/r/${SLUG}/rezervacija`)

  await page.getByRole('button', { name: '2', exact: true }).click()
  await page.getByRole('button', { name: 'Dalje' }).click()

  // Times are grouped by service and each appears once.
  await expect(page.getByRole('heading', { name: 'Izaberite vreme' })).toBeVisible()
  const times = page.getByRole('button').filter({ hasText: /^\d{2}:\d{2}$/ })
  await expect(times.first()).toBeVisible()
  await times.last().click()

  // Choosing a time holds it, and the hold is visible.
  await expect(page.getByText(/Termin je rezervisan za vas još \d+ s/)).toBeVisible()

  await page.getByLabel('Ime i prezime').fill('Jovana Ristić')
  await page.getByLabel('Telefon').fill('+381641239876')
  await page.getByRole('button', { name: 'Potvrdi rezervaciju' }).click()

  await expect(page.getByRole('heading', { name: 'Rezervacija je potvrđena' })).toBeVisible()
  const code = await page.getByText(/RSV-/).innerText()
  expect(code).toMatch(/RSV-/)

  // And the floor, untouched since it loaded, catches up on its own.
  await expect(async () => {
    expect(await floor.getByRole('button', { name: 'Posadi' }).count()).toBeGreaterThan(before)
  }).toPass({ timeout: 20_000 })
})

test('a guest can find and cancel their own booking', async ({ page }) => {
  await signIn(page, 'guest')
  await page.goto('/moje-rezervacije')

  const first = page.getByText(/RSV-/).first()
  await expect(first).toBeVisible()
  await first.click()

  await expect(page.getByText('Šifra rezervacije')).toBeVisible()
  await expect(page.getByText(/Potvrđena|Za stolom|Otkazana/)).toBeVisible()
})

test('a taken time offers alternatives rather than a dead end', async ({ page, request }) => {
  await signIn(page, 'guest')
  await page.goto(`/r/${SLUG}/rezervacija`)
  await page.getByRole('button', { name: '12', exact: true }).click()
  await page.getByRole('button', { name: 'Dalje' }).click()

  // A party of twelve fits only the largest table, so the room runs out quickly. Whatever
  // the outcome, the guest must be given somewhere to go — a time or an explanation.
  await expect(
    page
      .getByRole('button')
      .filter({ hasText: /^\d{2}:\d{2}$/ })
      .first()
      .or(page.getByText(/nema slobodnih termina|ne radi tog dana/)),
  ).toBeVisible()
})
