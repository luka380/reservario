import { expect, test } from './fixtures'
import { SLUG } from './accounts'
import { expectSignedIn } from './helpers'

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
  const bill = page.getByText('#1', { exact: true }).locator('..')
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
})

test('a server may not void a line, and is told why', async ({ as }) => {
  const page = await as('server')
  await page.goto(`/sala/${SLUG}`)

  const seated = page.locator('button[data-state="SEATED"]').first()
  if ((await seated.count()) === 0) test.skip(true, 'no seated table to inspect')
  await seated.click()

  const voidButton = page.getByRole('button', { name: 'Storniraj' }).first()
  if ((await voidButton.count()) === 0) test.skip(true, 'no line to void')

  // Disabled with a reason, not hidden: the server has to know a manager can do it.
  await expect(voidButton).toBeDisabled()
  await expect(voidButton).toHaveAttribute('title', /ovlašćenje menadžera/)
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
