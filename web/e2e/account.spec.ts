import { stranger } from './accounts'
import { linkFor } from './api'
import { expect, signIn, test } from './fixtures'

test('a forgotten password is replaced through the mail, and the link works once', async ({ page, request }) => {
  const person = stranger('Zaboravni Gost')
  await expect(async () => {
    expect((await request.post('/api/auth/register', { data: person })).ok()).toBeTruthy()
  }).toPass({ timeout: 90_000, intervals: [15_000] })

  await page.goto('/prijava')
  await page.getByRole('link', { name: 'Zaboravljena lozinka' }).click()
  await page.getByLabel('E-adresa').fill(person.email)
  await expect(async () => {
    await page.getByRole('button', { name: 'Pošalji link' }).click()
    await expect(page.getByText('Ako postoji nalog sa adresom')).toBeVisible({ timeout: 5_000 })
  }).toPass({ timeout: 90_000, intervals: [15_000] })

  const link = await linkFor(person.email, '/nova-lozinka')
  const password = `${person.password}-nova`
  await page.goto(link)
  await page.getByRole('textbox', { name: 'Nova lozinka' }).fill(password)
  await expect(async () => {
    await page.getByRole('button', { name: 'Sačuvaj lozinku' }).click()
    await expect(page.getByText('Lozinka je promenjena.')).toBeVisible({ timeout: 5_000 })
  }).toPass({ timeout: 90_000, intervals: [15_000] })

  await page.getByRole('link', { name: 'Prijavi se' }).last().click()
  await signIn(page, { email: person.email, password })
  await expect(page.getByRole('button', { name: 'Odjavi se' })).toBeVisible()

  await page.goto('/')
  await page.goto(link)
  await page.getByRole('textbox', { name: 'Nova lozinka' }).fill(`${password}-opet`)
  await expect(async () => {
    await page.getByRole('button', { name: 'Sačuvaj lozinku' }).click()
    await expect(page.getByRole('alert')).toContainText('istekao')
  }).toPass({ timeout: 90_000, intervals: [15_000] })
})

test('reloading again and again does not sign anybody out', async ({ as }) => {
  const page = await as('guest')
  await page.goto('/moje-rezervacije')
  await expect(page.getByRole('button', { name: 'Odjavi se' })).toBeVisible()
  // Each of these leaves before the answer with the new token has arrived.
  for (let i = 0; i < 6; i++) await page.reload({ waitUntil: 'commit' })
  await expect(page.getByRole('button', { name: 'Odjavi se' })).toBeVisible()
  await page.close()
})
