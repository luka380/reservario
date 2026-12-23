import { test } from './fixtures'
import { SLUG } from './accounts'
import { businessDate, expectSignedIn } from './helpers'

/**
 * The README's screenshots, taken from the running system.
 *
 * Not a test — a generator, tagged so it never runs with the suite. Screenshots drawn by
 * hand go stale the moment the design changes; these are one command away from being
 * regenerated, which is the only way they stay true.
 *
 *   npx playwright test e2e/screenshots.spec.ts --grep @screenshots
 */
const shots = '../docs/images'

test('@screenshots the guest site', async ({ as }) => {
  const page = await as('guest')
  await page.goto('/')
  await page.waitForSelector('text=Tri šešira')
  await page.screenshot({ path: `${shots}/01-guest-landing.png` })

  await page.goto(`/r/${SLUG}/rezervacija`)
  await expectSignedIn(page)
  await page.getByLabel('Datum').fill(businessDate(2))
  await page.getByRole('button', { name: '2', exact: true }).click()
  await page.getByRole('button', { name: 'Dalje' }).click()
  await page.waitForSelector('text=Večera')
  await page.screenshot({ path: `${shots}/02-booking-times.png` })
})

test('@screenshots the staff floor', async ({ as }) => {
  const page = await as('host')
  await page.goto(`/sala/${SLUG}`)
  await page.waitForSelector('text=Uživo')
  await page.waitForTimeout(1500)
  await page.screenshot({ path: `${shots}/03-floor.png` })
})

test('@screenshots a table at the till', async ({ as }) => {
  const page = await as('manager')
  await page.goto(`/sala/${SLUG}`)
  await expectSignedIn(page)
  await page.locator('button[data-state="FREE"]').first().click()
  await page.getByRole('button', { name: 'Gost bez najave' }).click()
  for (const item of ['Ćevapi', 'Srpska salata', 'Domaće vino']) {
    await page.getByRole('button', { name: new RegExp(item) }).first().click()
    const add = page.getByRole('button', { name: 'Dodaj' })
    await add.click()
    await add.waitFor({ state: 'detached' })
  }
  await page.waitForTimeout(1500)
  await page.screenshot({ path: `${shots}/06-till.png` })

  await page.getByRole('button', { name: 'Naplati' }).click()
  await page.getByRole('button', { name: 'Zatvori sto' }).click()
  await page.waitForURL(new RegExp(`/sala/${SLUG}$`))
})

test('@screenshots the schedule editor', async ({ as }) => {
  const page = await as('manager')
  await page.goto(`/uprava/${SLUG}/raspored`)
  await page.waitForSelector('text=Redovan raspored')
  await page.waitForTimeout(1500)
  await page.screenshot({ path: `${shots}/04-schedule.png` })
})

test('@screenshots the timeline', async ({ as }) => {
  const page = await as('manager')
  await page.goto(`/uprava/${SLUG}/istorija`)
  await page.waitForSelector('text=račun')
  await page.waitForTimeout(1500)
  await page.screenshot({ path: `${shots}/05-timeline.png` })
})
