import type { Page } from '@playwright/test'
import { ACCOUNTS, SLUG, stranger } from './accounts'
import { bookByPhone, cancelBookings, day, linkFor } from './api'
import { expect, signIn, test } from './fixtures'

const TIME = /^\d\d:\d\d$/

async function chooseTime(page: Page, date: string, partySize = '2') {
  await page.goto(`/r/${SLUG}/rezervacija?datum=${date}&gostiju=${partySize}`)
  await page.getByRole('button', { name: TIME }).last().click()
  await expect(page.getByRole('timer')).toContainText('Čuvamo vam termin')
}

async function fillIn(page: Page, name: string, email: string) {
  await page.getByLabel('Ime i prezime').fill(name)
  await page.getByLabel('Telefon').fill('+381 64 555 77 88')
  await page.getByLabel('E-adresa').fill(email)
}

test('a guest without an account books, comes back with the code, changes it and cancels', async ({ page }) => {
  const { email } = stranger('Gost')
  await chooseTime(page, day(8))
  await fillIn(page, 'Jovana Ristić', email)
  await page.getByRole('button', { name: 'Potvrdi rezervaciju' }).click()
  await expect(page.getByText('Rezervacija je potvrđena')).toBeVisible()
  const path = new URL(page.url()).pathname
  // The link in the email leads to the same place.
  expect(await linkFor(email, '/rezervacija/')).toBe(path)

  await test.step('the code alone is not enough', async () => {
    await page.evaluate(() => sessionStorage.clear())
    await page.goto('/rezervacija')
    await page.getByLabel('Šifra rezervacije').fill(path.split('/').at(-1)!.toLowerCase())
    await page.getByLabel('Telefon ili e-adresa').fill('0000')
    await page.getByRole('button', { name: 'Prikaži rezervaciju' }).click()
    await expect(page.getByRole('alert')).toBeVisible()
    await page.getByLabel('Telefon ili e-adresa').fill('7788')
    await page.getByRole('button', { name: 'Prikaži rezervaciju' }).click()
    await expect(page.getByText('Jovana Ristić')).toBeVisible()
  })

  await test.step('another day and one person more', async () => {
    await page.getByRole('button', { name: 'Promeni rezervaciju' }).click()
    const sheet = page.getByRole('dialog')
    await sheet.getByLabel('Datum').fill(day(9))
    await sheet.getByLabel('Broj gostiju').fill('3')
    await sheet.getByRole('button', { name: TIME }).first().click()
    await sheet.getByRole('button', { name: 'Sačuvaj izmenu' }).click()
    await expect(sheet).toBeHidden()
    await expect(page.getByText('3 osobe')).toBeVisible()
  })

  await test.step('and then not coming after all', async () => {
    await page.getByRole('button', { name: 'Otkaži rezervaciju' }).click()
    await page.getByRole('dialog').getByRole('button', { name: 'Otkaži rezervaciju' }).click()
    await expect(page.getByText('Otkazana')).toBeVisible()
    await expect(page.getByRole('link', { name: 'Rezerviši ponovo' })).toBeVisible()
  })
})

test('signing in half way keeps the table, and the booking is on the account', async ({ browser }) => {
  const context = await browser.newContext()
  const page = await context.newPage()
  await chooseTime(page, day(10))
  await page.locator('main').getByRole('link', { name: 'Prijavi se' }).click()
  await signIn(page, ACCOUNTS.guest)
  await expect(page.getByRole('timer')).toBeVisible()
  await expect(page.getByLabel('Ime i prezime')).toHaveValue(ACCOUNTS.guest.displayName)
  await page.getByRole('button', { name: 'Potvrdi rezervaciju' }).click()
  await expect(page.getByText('Rezervacija je potvrđena')).toBeVisible()
  const code = new URL(page.url()).pathname.split('/').at(-1)!

  await page.goto('/moje-rezervacije')
  await page.getByRole('link', { name: new RegExp(code) }).click()
  await page.getByRole('button', { name: 'Otkaži rezervaciju' }).click()
  await page.getByRole('dialog').getByRole('button', { name: 'Otkaži rezervaciju' }).click()
  await expect(page.getByText('Otkazana')).toBeVisible()
  await context.close()
})

test('whoever is slower is told so, and offered another time', async ({ page }) => {
  const date = day(11)
  const booked = [await bookByPhone(day(12), 'Da se domaćin prijavi')]
  await page.goto(`/r/${SLUG}/rezervacija?datum=${date}&gostiju=11`)
  const time = (await page.getByRole('button', { name: TIME }).first().innerText()).trim()
  // There are two places for eleven people at most, and all go while this guest is still thinking.
  for (let place = 0; place < 2; place++) {
    const taken = await bookByPhone(date, 'Brži Gost', { partySize: 11, at: time }).catch(() => null)
    if (taken) booked.push(taken)
  }
  await page.getByRole('button', { name: time }).click()
  await expect(page.getByText('Neko je upravo uzeo taj termin.')).toBeVisible()
  await cancelBookings(booked)
})
