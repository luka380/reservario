import { expect, test } from '@playwright/test'
import { SLUG } from './accounts'
import { signIn } from './helpers'

/**
 * A server takes an order and settles the bill.
 *
 * Runs on a tablet-sized viewport because that is the device this screen was designed for,
 * and a till that needs a mouse is a till nobody uses.
 */
test('a server opens a table, orders with a modifier, and the bill adds up', async ({ page }) => {
  await signIn(page, 'server')
  await page.goto(`/sala/${SLUG}`)

  // Pick a free table and open a bill on it.
  const table = page.getByRole('button', { name: /^S\d+ — Slobodan$/ }).first()
  await expect(table).toBeVisible()
  await table.click()
  await page.getByRole('button', { name: 'Gost bez najave' }).click()

  await expect(page.getByRole('heading', { name: 'Jelovnik' })).toBeVisible()

  // An item with a required choice cannot be added until the choice is made.
  await page.getByRole('button', { name: /Pljeskavica/ }).click()
  const add = page.getByRole('button', { name: 'Dodaj' })
  await expect(add).toBeDisabled()
  await page.getByRole('button', { name: 'Srednje pečeno' }).click()
  await expect(add).toBeEnabled()
  await add.click()

  // The order and the bill must agree. They did not, for a while: the bill was created
  // empty when the till opened and never claimed anything ordered afterwards.
  await expect(page.getByText('Pljeskavica')).toBeVisible()
  await expect(page.getByText('1×')).toBeVisible()

  await expect(async () => {
    const bill = await page.locator('text=/^#1$/').locator('..').innerText()
    expect(bill).not.toContain('0,00 RSD')
  }).toPass({ timeout: 20_000 })
})

test('a server may not void a line, and is told why', async ({ page }) => {
  await signIn(page, 'server')
  await page.goto(`/sala/${SLUG}`)

  const open = page.getByRole('button', { name: /^S\d+ — Zauzet$/ }).first()
  if ((await open.count()) === 0) test.skip(true, 'no open table to inspect')
  await open.click()

  const voidButton = page.getByRole('button', { name: 'Storniraj' }).first()
  if ((await voidButton.count()) === 0) test.skip(true, 'no line to void')

  // Disabled with a reason, not hidden: the server has to know a manager can do it.
  await expect(voidButton).toBeDisabled()
  await expect(voidButton).toHaveAttribute('title', /ovlašćenje menadžera/)
})

test('a manager sees the schedule preview and its diff', async ({ page }) => {
  await signIn(page, 'manager')
  await page.goto(`/uprava/${SLUG}/raspored`)

  await expect(page.getByRole('heading', { name: /Pregled narednih \d+ dana/ })).toBeVisible()
  // The count is what a manager needs before pressing apply.
  await expect(page.getByText(/Menja se \d+ od \d+ dana/)).toBeVisible()
  await expect(page.getByText('Redovan raspored')).toBeVisible()
})

test('a server cannot reach the schedule editor', async ({ page }) => {
  await signIn(page, 'server')
  await page.goto(`/uprava/${SLUG}/raspored`)

  await expect(page.getByText('Nemate ovlašćenje za ovu radnju.')).toBeVisible()
})
