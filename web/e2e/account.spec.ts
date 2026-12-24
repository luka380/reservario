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
  // The page before this one has a field with the same name.
  await page.getByRole('heading', { name: 'Zaboravljena lozinka' }).waitFor()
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

test('somebody corrects their name, and moves to another address', async ({ page, request }) => {
  const person = stranger('Pogrešno Ime')
  await expect(async () => {
    expect((await request.post('/api/auth/register', { data: person })).ok()).toBeTruthy()
  }).toPass({ timeout: 90_000, intervals: [15_000] })
  await page.goto('/prijava')
  await signIn(page, person)
  await expect(page.getByRole('button', { name: 'Odjavi se' })).toBeVisible()

  await page.goto('/nalog')
  await page.getByLabel('Ime i prezime').fill('Pravo Ime')
  await page.getByRole('button', { name: 'Sačuvaj' }).click()
  await expect(page.getByText('Sačuvano.')).toBeVisible()

  const { email } = stranger('')
  await page.getByLabel('Nova e-adresa').fill(email)
  await page.getByLabel('Vaša lozinka').fill(person.password)
  await expect(async () => {
    await page.getByRole('button', { name: 'Promeni e-adresu' }).click()
    await expect(page.getByText(`Link je poslat na ${email}`)).toBeVisible({ timeout: 5_000 })
  }).toPass({ timeout: 90_000, intervals: [15_000] })
  await expect(page.getByText(person.email)).toBeVisible()
  await page.goto(await linkFor(email, '/potvrda-emaila'))
  await expect(page.getByText('E-adresa je potvrđena.')).toBeVisible()
  await page.goto('/nalog')
  await expect(page.getByText(email)).toBeVisible()
  await expect(page.getByLabel('Ime i prezime')).toHaveValue('Pravo Ime')
})

test('a new password signs the other devices out at once, and not this one', async ({ browser, request }) => {
  const person = stranger('Dva Uređaja')
  await expect(async () => {
    expect((await request.post('/api/auth/register', { data: person })).ok()).toBeTruthy()
  }).toPass({ timeout: 90_000, intervals: [15_000] })
  const [here, elsewhere] = await Promise.all([1, 2].map(async () => (await browser.newContext()).newPage()))
  for (const page of [here!, elsewhere!]) {
    await page.goto('/prijava')
    await signIn(page, person)
    await page.getByRole('button', { name: 'Odjavi se' }).waitFor()
  }

  await here!.goto('/nalog')
  await here!.getByLabel('Trenutna lozinka').fill(person.password)
  await here!.getByRole('textbox', { name: 'Nova lozinka' }).fill(`${person.password}-nova`)
  await expect(async () => {
    await here!.getByRole('button', { name: 'Promena lozinke' }).click()
    await expect(here!.getByText('Lozinka je promenjena.')).toBeVisible({ timeout: 5_000 })
  }).toPass({ timeout: 90_000, intervals: [15_000] })

  await here!.goto('/moje-rezervacije')
  await expect(here!.getByRole('button', { name: 'Odjavi se' })).toBeVisible()
  // The other one still has the token it was given, and it opens nothing.
  await elsewhere!.getByRole('link', { name: 'Moje rezervacije' }).click()
  await expect(elsewhere!).toHaveURL(/\/prijava$/)
  for (const page of [here!, elsewhere!]) await page.context().close()
})

test('reloading again and again does not sign anybody out', async ({ as }) => {
  const page = await as('guest')
  await page.goto('/moje-rezervacije')
  await expect(page.getByRole('button', { name: 'Odjavi se' })).toBeVisible()
  // Each of these leaves before the answer with the new token has arrived. The address is opened
  // again because Chromium now and then refuses reload() on a page that has only just come up.
  for (let i = 0; i < 6; i++) await page.goto('/moje-rezervacije', { waitUntil: 'commit' })
  await expect(page.getByRole('button', { name: 'Odjavi se' })).toBeVisible()
  await page.close()
})
