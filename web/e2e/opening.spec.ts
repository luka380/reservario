import { expect, test } from './fixtures'
import { stranger } from './accounts'
import { clock, linkFor } from './api'

/**
 * From nothing to the first paid booking, by one person, with nothing but the screens: an
 * account, a restaurant, its tables, hours and menu, a guest who books, and their bill.
 */
test('somebody new opens a restaurant and is paid by the first guest who booked', async ({ browser }) => {
  test.setTimeout(420_000)
  const owner = stranger('Mira Kovač')
  const name = `Kod Mire ${owner.unique}`
  const context = await browser.newContext()
  const page = await context.newPage()
  const sheet = page.getByRole('dialog')
  const save = () => sheet.getByRole('button', { name: 'Sačuvaj', exact: true }).click()

  await test.step('an account, and an address that is confirmed', async () => {
    await page.goto('/')
    await page.getByRole('link', { name: 'Dodajte svoj restoran' }).click()
    await page.getByLabel('Ime i prezime').fill(owner.displayName)
    await page.getByLabel('E-adresa').fill(owner.email)
    await page.getByLabel('Lozinka', { exact: true }).fill(owner.password)
    await page.locator('main').getByRole('button', { name: 'Napravi nalog' }).click()
    await expect(page.getByText('Prvo potvrdite svoju e-adresu')).toBeVisible({ timeout: 90_000 })
    await page.goto(await linkFor(owner.email, '/potvrda-emaila'))
    await expect(page.getByText('E-adresa je potvrđena.')).toBeVisible()
  })

  await test.step('a restaurant', async () => {
    await page.goto('/novi-restoran')
    await page.getByLabel('Naziv').fill(name)
    await page.getByRole('textbox', { name: 'Grad' }).fill('Niš')
    await page.getByLabel('Ulica i broj').fill('Obilićev venac 5')
    await page.getByRole('button', { name: 'Napravi restoran' }).click()
    await expect(page.getByRole('heading', { name, level: 1 })).toBeVisible({ timeout: 40_000 })
    await expect(page.getByRole('button', { name: 'Objavi restoran' })).toBeDisabled()
  })

  await test.step('a room with two tables', async () => {
    await page.getByRole('link', { name: 'Dodajte stolove' }).click()
    await page.getByRole('button', { name: 'Dodaj prostor' }).click()
    await sheet.getByLabel('Naziv prostora').fill('Sala')
    await save()
    await expect(sheet).toBeHidden()
    await page.getByRole('button', { name: 'Dodaj sto' }).click()
    await sheet.getByLabel('Oznaka').fill('S1')
    await sheet.getByRole('button', { name: 'Sačuvaj i dodaj sledeći' }).click()
    await expect(sheet.getByLabel('Oznaka')).toHaveValue('S2')
    await save()
    await expect(page.getByRole('button', { name: /^Sto S\d/ })).toHaveCount(2)
  })

  await test.step('opening hours, published', async () => {
    await page.getByRole('link', { name: 'Radno vreme' }).click()
    await page.getByRole('button', { name: 'Podesi radno vreme' }).click()
    await save()
    await page.getByRole('button', { name: 'Dodaj pravilo' }).click()
    await sheet.getByLabel('Naziv (npr. ručak)').fill('Večera')
    // Round the clock from this hour on, so that a table is to be had now, whenever this runs.
    const hour = clock(new Date().toISOString()).slice(0, 2)
    const lastHour = String((Number(hour) + 23) % 24).padStart(2, '0')
    await sheet.getByLabel('Otvaranje').fill(`${hour}:00`)
    await sheet.getByLabel('Zatvaranje').fill(`${lastHour}:59`)
    await expect(sheet.getByText(/Menja se \d+ dan/)).toBeVisible()
    await save()
    await page.getByRole('button', { name: 'Objavi radno vreme' }).click()
    await expect(page.getByRole('tab', { name: 'Kalendar' })).toHaveAttribute('aria-selected', 'true')
  })

  await test.step('a menu with one dish', async () => {
    await page.getByRole('link', { name: 'Jelovnik' }).click()
    await page.getByRole('button', { name: 'Napravi jelovnik' }).click()
    await page.getByRole('button', { name: 'Dodaj grupu' }).click()
    await sheet.getByLabel('Naziv grupe').fill('Glavna jela')
    await save()
    await page.getByRole('button', { name: 'Dodaj jelo', exact: true }).click()
    await sheet.getByLabel('Naziv', { exact: true }).fill('Punjene paprike')
    await sheet.getByLabel('Cena (RSD)').fill('850')
    await save()
    await expect(page.getByText('850,00 RSD')).toBeVisible()
  })

  await test.step('it opens to guests', async () => {
    await page.getByRole('link', { name: 'Pregled' }).click()
    await page.getByRole('button', { name: 'Objavi restoran' }).click()
    await expect(page.getByText('Pre nego što gosti mogu da rezervišu')).toBeHidden()
  })

  const address = new URL(page.url()).pathname.split('/')[2]!
  const visitor = await browser.newContext()
  const guest = await visitor.newPage()
  await test.step('a guest without an account finds it and books', async () => {
    await guest.goto('/')
    await guest.getByLabel('Restoran ili grad').fill(name)
    await guest.getByRole('link', { name }).click()
    await guest.getByRole('link', { name: 'Rezerviši sto' }).first().click()
    await guest.getByRole('button', { name: /^\d\d:\d\d$/ }).first().click()
    await guest.getByLabel('Ime i prezime').fill('Prvi Gost')
    await guest.getByLabel('Telefon').fill('+381641112222')
    await guest.getByLabel('E-adresa').fill('prvi.gost@example.com')
    await guest.getByRole('button', { name: 'Potvrdi rezervaciju' }).click()
    await expect(guest.getByText('Rezervacija je potvrđena')).toBeVisible()
  })

  await test.step('and books for a later time as well', async () => {
    await guest.goto(`/r/${address}/rezervacija`)
    await guest.getByRole('button', { name: /^\d\d:\d\d$/ }).last().click()
    await guest.getByLabel('Ime i prezime').fill('Drugi Gost')
    await guest.getByLabel('Telefon').fill('+381641112222')
    await guest.getByLabel('E-adresa').fill('prvi.gost@example.com')
    await guest.getByRole('button', { name: 'Potvrdi rezervaciju' }).click()
    await expect(guest.getByText('Rezervacija je potvrđena')).toBeVisible()
  })

  await test.step('they arrive and are seated', async () => {
    await page.goto(`/sala/${address}`)
    await page.getByRole('button', { name: /Prvi Gost/ }).first().click()
    await page.getByRole('button', { name: 'Smesti za sto' }).click()
    await expect(page.getByRole('button', { name: /Zauzet, Prvi Gost/ })).toBeVisible()
  })

  await test.step('they eat, pay and get a receipt', async () => {
    await page.getByRole('link', { name: 'Porudžbina i račun' }).click()
    await page.getByRole('button', { name: /Punjene paprike/ }).click()
    await page.getByRole('button', { name: /Dodaj u porudžbinu/ }).click()
    await page.getByRole('button', { name: 'Pošalji u kuhinju' }).click()
    await page.getByRole('button', { name: /^Naplati/ }).first().click()
    await sheet.getByRole('button', { name: /^Naplati/ }).click()
    await page.getByRole('button', { name: 'Izdaj račun' }).click()
    await expect(page.getByText('Obilićev venac 5')).toBeVisible()
    await expect(page.getByText('850,00 RSD').first()).toBeVisible()
  })

  const table = page.url()
  const closeForGood = async () => {
    await page.goto(`/uprava/${address}/podesavanja`)
    await page.getByRole('button', { name: 'Zatvori restoran zauvek' }).click()
    await sheet.getByLabel(/^Upišite ime restorana/).fill(name)
    await sheet.getByRole('button', { name: 'Zatvori restoran zauvek' }).click()
  }

  await test.step('the owner cannot close for good while a table is open', async () => {
    await closeForGood()
    await expect(sheet.getByRole('alert')).toContainText('Pre zatvaranja naplatite račune i oslobodite stolove: ')
    await page.goto(table)
    await page.getByRole('button', { name: 'Zatvori sto' }).click()
    await expect(page).not.toHaveURL(table)
  })

  await test.step('hiding it leaves the guest their booking', async () => {
    await page.goto(`/uprava/${address}/podesavanja`)
    await page.getByRole('button', { name: 'Sakrij od gostiju' }).click()
    await expect(page.getByRole('button', { name: 'Objavi restoran' })).toBeVisible()
    await expect(async () => {
      await guest.reload()
      await expect(guest.getByText(/Restoran trenutno ne prima rezervacije/)).toBeVisible({ timeout: 2_000 })
    }).toPass({ timeout: 20_000 })
    await expect(guest.getByRole('heading', { name })).toBeVisible()
    await expect(guest.getByRole('button', { name: 'Otkaži rezervaciju' })).toBeVisible()
  })

  await test.step('it closes, the guest reads why, and the owner still has its receipts', async () => {
    await closeForGood()
    await expect(page).toHaveURL(/\/moji-restorani$/)
    await expect(async () => {
      await guest.reload()
      await expect(guest.getByText('Restoran je zauvek zatvoren.')).toBeVisible({ timeout: 2_000 })
    }).toPass({ timeout: 20_000 })
    await expect(guest.getByRole('heading', { name })).toBeVisible()

    await page.getByRole('link', { name }).click()
    await expect(page.getByText('Restoran je trajno zatvoren.')).toBeVisible()
    await page.getByRole('status').getByRole('link', { name: 'Računi' }).click()
    await expect(page.getByText('850,00 RSD').first()).toBeVisible()
  })
  await visitor.close()
  await context.close()
})
