import type { Page } from '@playwright/test'
import { SLUG, stranger } from './accounts'
import { API, day, linkFor, publishHours } from './api'
import { expect, signIn, test } from './fixtures'

const sheet = (page: Page) => page.getByRole('dialog').last()
const save = (page: Page) => sheet(page).getByRole('button', { name: 'Sačuvaj', exact: true }).click()
const row = (page: Page, text: string) => page.getByRole('listitem').filter({ hasText: text })
const unique = () => String(Date.now() % 100_000)

test('the room: an area, two tables, a combination of them, and all of it taken away again', async ({ as }) => {
  const page = await as('manager')
  const mark = unique()
  const [first, second] = [`X${mark}a`, `X${mark}b`]
  await page.goto(`/uprava/${SLUG}/sala`)
  await page.getByRole('button', { name: 'Dodaj prostor' }).click()
  await sheet(page).getByLabel('Naziv prostora').fill(`Galerija ${mark}`)
  await sheet(page).getByLabel('U zatvorenom').uncheck()
  await save(page)
  await expect(row(page, `Galerija ${mark}`)).toContainText('Napolju')

  await page.getByRole('button', { name: 'Dodaj sto' }).click()
  await sheet(page).getByLabel('Oznaka').fill(first)
  await sheet(page).getByLabel('Prostor').selectOption({ label: `Galerija ${mark}` })
  await sheet(page).getByRole('button', { name: 'Sačuvaj i dodaj sledeći' }).click()
  await expect(sheet(page).getByLabel('Oznaka')).not.toHaveValue(first)
  await test.step('the same name twice is refused in words', async () => {
    await sheet(page).getByLabel('Oznaka').fill(first)
    await save(page)
    await expect(sheet(page).getByRole('alert')).toBeVisible()
  })
  await sheet(page).getByLabel('Oznaka').fill(second)
  await save(page)
  // Closing gives the focus back to the button that opened it, and the arrow would go there.
  await expect(sheet(page)).toBeHidden()

  const table = page.getByRole('button', { name: new RegExp(`^Sto ${first},`) })
  await test.step('moved with the keyboard', async () => {
    const before = await table.evaluate((element) => element.style.left)
    await table.focus()
    await page.keyboard.press('ArrowRight')
    await expect(async () => expect(await table.evaluate((element) => element.style.left)).not.toBe(before)).toPass()
  })

  await page.getByRole('button', { name: 'Dodaj spoj' }).click()
  await sheet(page).getByRole('button', { name: new RegExp(`^${first}`) }).click()
  await sheet(page).getByRole('button', { name: new RegExp(`^${second}`) }).click()
  await expect(sheet(page).getByLabel('Naziv spoja')).toHaveValue(`${first}+${second}`)
  await save(page)
  await expect(row(page, `${first}+${second}`)).toBeVisible()

  for (const label of [first, second]) {
    await page.getByRole('button', { name: new RegExp(`^Sto ${label},`) }).click()
    await sheet(page).getByRole('button', { name: 'Ukloni sto' }).click()
    await sheet(page).getByRole('button', { name: 'Ukloni sto' }).click()
    await expect(page.getByRole('button', { name: new RegExp(`^Sto ${label},`) })).toHaveCount(0)
  }
  await expect(row(page, `${first}+${second}`)).toHaveCount(0)
  await row(page, `Galerija ${mark}`).getByRole('button', { name: 'Izmeni' }).click()
  await sheet(page).getByRole('button', { name: 'Ukloni prostor' }).click()
  await expect(row(page, `Galerija ${mark}`)).toHaveCount(0)
  await page.close()
})

test('a table is divided on the floor and put together again', async ({ as }) => {
  const page = await as('manager')
  await page.goto(`/sala/${SLUG}`)
  await page.getByRole('button', { name: /^S5, / }).click()
  await page.getByRole('button', { name: 'Podeli sto' }).click()
  await sheet(page).getByRole('button', { name: 'Podeli sto' }).click()
  await expect(page.getByRole('button', { name: /^S5\/A, / })).toBeVisible()
  await page.getByRole('button', { name: /^S5\/A, / }).click()
  await page.getByRole('button', { name: 'Sastavi sto' }).click()
  await expect(page.getByRole('button', { name: /^S5, / })).toBeVisible()
  await page.close()
})

test('hours: a holiday is previewed, published, and guests are told', async ({ as, browser }) => {
  const page = await as('manager')
  // Not on New Year's Eve, which the demo already has a rule for.
  const holiday = day(40).endsWith('12-31') ? day(41) : day(40)
  // A new day comes into reach every midnight, and would be counted with the one changed here.
  await publishHours()
  await page.goto(`/uprava/${SLUG}/raspored`)
  await page.getByRole('button', { name: 'Dodaj pravilo' }).first().click()
  await sheet(page).getByLabel('Kada važi').selectOption('Jednog datuma')
  await sheet(page).getByLabel('Datum', { exact: true }).fill(holiday)
  await sheet(page).getByLabel('Tada ne radimo').check()
  await sheet(page).getByLabel('Napomena').fill('Renoviranje')
  await expect(sheet(page).getByText('Menja se 1 dan, kada objavite:')).toBeVisible()
  await save(page)
  await page.getByRole('button', { name: 'Objavi radno vreme' }).click()
  const calendar = page.getByRole('button', { name: /Renoviranje/ })
  await expect(calendar).toContainText('Zatvoreno')

  const visitor = await (await browser.newContext()).newPage()
  await visitor.goto(`/r/${SLUG}/rezervacija?datum=${holiday}`)
  await expect(visitor.getByText('Restoran tog dana ne radi.')).toBeVisible()
  await expect(visitor.getByText('Renoviranje')).toBeVisible()

  await test.step('one day opened by hand, then returned to the rules', async () => {
    await calendar.click()
    await sheet(page).getByRole('button', { name: 'Otvori ovaj dan' }).click()
    await expect(page.getByText('Poseban dan')).toBeVisible()
    await page.getByRole('button', { name: /Poseban dan/ }).click()
    await sheet(page).getByRole('button', { name: 'Vrati na pravila' }).click()
    await expect(page.getByText('Poseban dan')).toHaveCount(0)
  })

  await test.step('and the rule is dropped', async () => {
    await page.getByRole('tab', { name: 'Pravila' }).click()
    await row(page, 'Renoviranje').last().getByRole('button', { name: 'Izmeni' }).click()
    await sheet(page).getByRole('button', { name: 'Obriši pravilo' }).click()
    await sheet(page).getByRole('button', { name: 'Obriši pravilo' }).click()
    await page.getByRole('button', { name: 'Objavi radno vreme' }).click()
    await expect(page.getByRole('button', { name: /Renoviranje/ })).toHaveCount(0)
  })
  await visitor.context().close()
  await page.close()
})

test('how long guests stay is changed, and overlapping rows are refused', async ({ as }) => {
  const page = await as('manager')
  await page.goto(`/uprava/${SLUG}/raspored`)
  await page.getByRole('tab', { name: 'Trajanje posete' }).click()
  const minutes = page.getByLabel('Minuta').first()
  const before = await minutes.inputValue()
  await minutes.fill('105')
  await page.getByRole('button', { name: 'Sačuvaj' }).click()
  await expect(page.getByText('Sačuvano.')).toBeVisible()
  await page.reload()
  await page.getByRole('tab', { name: 'Trajanje posete' }).click()
  await expect(minutes).toHaveValue('105')
  await minutes.fill(before)
  await page.getByRole('button', { name: 'Sačuvaj' }).click()
  await expect(page.getByText('Sačuvano.')).toBeVisible()

  await page.getByLabel('Gostiju do').first().fill('9')
  await page.getByRole('button', { name: 'Sačuvaj' }).click()
  await expect(page.getByRole('alert')).toBeVisible()
  await page.close()
})

test('the menu: a dish is added, runs out, is priced again and goes', async ({ as, browser }) => {
  const page = await as('manager')
  const dish = `Proja ${unique()}`
  await page.goto(`/uprava/${SLUG}/jelovnik`)
  await page.getByRole('button', { name: 'Dodaj jelo', exact: true }).first().click()
  await sheet(page).getByLabel('Naziv', { exact: true }).fill(dish)
  await sheet(page).getByLabel('Cena (RSD)').fill('390,50')
  await save(page)
  await expect(row(page, dish).last()).toContainText('390,50 RSD')

  const visitor = await (await browser.newContext()).newPage()
  await visitor.goto(`/r/${SLUG}`)
  await expect(visitor.getByText(dish)).toBeVisible()
  await row(page, dish).last().getByRole('button', { name: 'Nema više' }).click()
  await expect(row(page, dish).last()).toContainText('Ponovo ima')

  await page.getByRole('tab', { name: 'Cene' }).click()
  await page.getByLabel(`Cena: ${dish}`).fill('420')
  await page.getByLabel(`Cena: ${dish}`).press('Enter')
  await page.getByRole('tab', { name: 'Jela i pića' }).click()
  await expect(row(page, dish).last()).toContainText('420,00 RSD')

  await row(page, dish).last().getByRole('button', { name: 'Izmeni' }).click()
  await sheet(page).getByRole('button', { name: 'Ukloni jelo' }).click()
  await sheet(page).getByRole('button', { name: 'Ukloni jelo' }).click()
  await expect(row(page, dish)).toHaveCount(0)
  await visitor.reload()
  await expect(visitor.getByRole('heading', { name: 'Jelovnik' })).toBeVisible()
  await expect(visitor.getByText(dish)).toHaveCount(0)
  await visitor.context().close()
  await page.close()
})

test('somebody is hired, gets a shift, sees it, and leaves', async ({ as, browser, request }) => {
  const person = stranger(`Nova Konobarica ${unique()}`)
  await expect(async () => {
    expect((await request.post(`${API}/auth/register`, { data: person })).ok()).toBeTruthy()
  }).toPass({ timeout: 90_000, intervals: [15_000] })
  const theirs = await (await browser.newContext()).newPage()
  await theirs.goto(await linkFor(person.email, '/potvrda-emaila'))
  await expect(theirs.getByText('E-adresa je potvrđena.')).toBeVisible()

  const page = await as('owner')
  await page.goto(`/uprava/${SLUG}/osoblje`)
  await page.getByRole('button', { name: 'Dodaj zaposlenog' }).click()
  await sheet(page).getByLabel('E-adresa naloga').fill('nikoga.nema@example.com')
  await sheet(page).getByRole('button', { name: 'Pronađi' }).click()
  await expect(sheet(page).getByRole('alert')).toBeVisible()
  await sheet(page).getByLabel('E-adresa naloga').fill(person.email)
  await sheet(page).getByRole('button', { name: 'Pronađi' }).click()
  await expect(sheet(page).getByLabel('Ime')).toHaveValue(person.displayName)
  await sheet(page).getByRole('button', { name: 'Dodaj zaposlenog' }).click()
  await expect(row(page, person.displayName)).toContainText('Konobar')

  await page.getByRole('tab', { name: 'Smene' }).click()
  await page.getByRole('button', { name: 'Sledeća nedelja' }).click()
  await page.getByRole('button', { name: 'Dodaj smenu' }).first().click()
  await sheet(page).getByLabel('Zaposleni').selectOption(person.displayName)
  await save(page)
  await row(page, person.displayName).getByRole('button', { name: 'Zaduži' }).click()
  await sheet(page).getByLabel('Zadužuje se za').selectOption('Bašta')
  await save(page)
  await expect(row(page, person.displayName)).toContainText('Bašta')
  await page.getByRole('button', { name: /^Objavi 1 smenu/ }).click()
  await expect(row(page, person.displayName)).toContainText('Objavljena')

  await test.step('they sign in, and the shift is there', async () => {
    await theirs.goto('/prijava')
    await signIn(theirs, person)
    await theirs.goto('/moje-smene')
    await expect(theirs.getByText('16:00–00:00')).toBeVisible()
    await theirs.goto(`/sala/${SLUG}`)
    await expect(theirs.getByRole('heading', { name: 'Sala', level: 1 })).toBeVisible()
  })

  await test.step('and then they stop working here', async () => {
    await page.getByRole('tab', { name: 'Zaposleni' }).click()
    await row(page, person.displayName).getByRole('button', { name: 'Više ne radi ovde' }).click()
    await sheet(page).getByRole('button', { name: 'Više ne radi ovde' }).click()
    await expect(row(page, person.displayName)).toHaveCount(0)
    await page.getByLabel('Prikaži i bivše').check()
    await expect(row(page, person.displayName)).toContainText('Ne radi više')
    await theirs.goto('/moje-smene')
    await expect(theirs.getByText('16:00–00:00')).toHaveCount(0)
  })
  await theirs.context().close()
  await page.close()
})

test('closing today says who is expected, and opening it again is as easy', async ({ as }) => {
  // The other restaurant, so that nobody else's evening is spoiled.
  const page = await as('owner')
  await page.goto('/sala/bistro-lipa/danas')
  await page.getByRole('button', { name: 'Zatvori za ovaj dan' }).click()
  await sheet(page).getByLabel('Razlog').fill('Nestala struja')
  await sheet(page).getByRole('button', { name: 'Zatvori za ovaj dan' }).click()
  await expect(page.getByText('Nestala struja')).toBeVisible()
  await page.getByRole('button', { name: 'Ponovo otvori' }).click()
  await expect(page.getByText('Nestala struja')).toHaveCount(0)
  await page.close()
})
