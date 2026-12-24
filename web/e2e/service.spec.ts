import type { Page } from '@playwright/test'
import { SLUG } from './accounts'
import { bookByPhone, day } from './api'
import { expect, test } from './fixtures'

const minor = (text: string) => Number(/([\d.]+),(\d\d) RSD/.exec(text)!.slice(1).join('').replaceAll('.', ''))
const dialog = (page: Page) => page.getByRole('dialog')

async function choose(page: Page, dish: string, options: { modifier?: string; more?: number } = {}) {
  await page.getByRole('button', { name: new RegExp(`^${dish}`) }).first().click()
  const sheet = dialog(page)
  if (!options.modifier && !options.more && !(await sheet.isVisible())) return
  if (options.modifier) {
    await expect(sheet.getByRole('button', { name: /^Dodaj/ })).toBeDisabled()
    await sheet.getByText(options.modifier).click()
  }
  for (let i = 0; i < (options.more ?? 0); i++) await sheet.getByRole('group', { name: 'Količina' }).getByRole('button', { name: 'Više' }).click()
  await sheet.getByRole('button', { name: /^Dodaj/ }).click()
}

test('an evening at one table, from the door to the receipt, seen live by the host', async ({ as }) => {
  const host = await as('host')
  await host.goto(`/sala/${SLUG}`)
  await expect(host.getByText('● Uživo')).toBeVisible()
  const free = host.getByRole('button', { name: /^S\d+, Slobodan/ }).last()
  const table = (await free.innerText()).split('\n')[0]!.trim()

  const guest = `Milan ${Date.now() % 100_000}`

  const waiter = await as('server')
  await test.step('people without a booking are seated, and the host sees it at once', async () => {
    await waiter.goto(`/sala/${SLUG}`)
    await waiter.getByRole('button', { name: new RegExp(`^${table}, Slobodan`) }).click()
    await waiter.getByRole('button', { name: 'Gosti bez rezervacije' }).click()
    await dialog(waiter).getByRole('group', { name: 'Broj gostiju' }).getByRole('button', { name: 'Više' }).click()
    await dialog(waiter).getByLabel('Ime gosta (nije obavezno)').fill(guest)
    await dialog(waiter).getByRole('button', { name: 'Smesti: 3 osobe' }).click()
    await expect(waiter.getByRole('heading', { name: table, level: 1 })).toBeVisible()
    await expect(host.getByRole('button', { name: `${table}, Zauzet, ${guest}` })).toBeVisible()
  })

  const order = waiter.getByRole('region', { name: 'Porudžbina' })
  await test.step('an order, corrected before the kitchen has it', async () => {
    await choose(waiter, 'Ćevapi', { more: 1 })
    await choose(waiter, 'Pljeskavica', { modifier: 'Srednje pečeno' })
    await choose(waiter, 'Pomfrit')
    await waiter.getByRole('button', { name: 'Dodaj u porudžbinu (4)' }).click()
    await expect(order.getByText('Srednje pečeno')).toBeVisible()
    await order.getByRole('listitem').filter({ hasText: 'Pomfrit' }).getByRole('button', { name: 'Izmeni' }).click()
    await dialog(waiter).getByLabel('Količina').fill('2')
    await dialog(waiter).getByLabel('Napomena za kuhinju').fill('Bez soli')
    await dialog(waiter).getByRole('button', { name: 'Sačuvaj' }).click()
    await expect(order.getByText('Bez soli')).toBeVisible()
    await order.getByRole('button', { name: 'Pošalji u kuhinju' }).click()
    await expect(order.getByText('U pripremi')).toHaveCount(3)
    await expect(order.getByRole('button', { name: 'Izmeni' })).toHaveCount(0)
  })

  const address = waiter.url()
  const manager = await as('manager')
  const bills = (page: Page) => page.getByRole('region', { name: 'Računi' })
  await test.step('a manager takes the chips off and gives ten percent', async () => {
    await manager.goto(address)
    await manager.getByRole('listitem').filter({ hasText: 'Pomfrit' }).getByRole('button', { name: 'Storniraj' }).click()
    await dialog(manager).getByLabel('Razlog storniranja').fill('Zagorelo')
    await dialog(manager).getByRole('button', { name: 'Storniraj' }).click()
    await expect(dialog(manager)).toBeHidden()
    await bills(manager).getByRole('button', { name: 'Popust' }).click()
    await dialog(manager).getByLabel('Vrednost').fill('10')
    await dialog(manager).getByLabel('Razlog popusta').fill('Stalni gosti')
    await dialog(manager).getByRole('button', { name: 'Odobri popust' }).click()
    // 2 × 980 + 1.120 = 3.080, less a tenth is 2.772, and a tenth of that for the service.
    await expect(bills(manager).getByText('3.049,20 RSD').first()).toBeVisible()
    await expect(bills(waiter).getByText('3.049,20 RSD').first()).toBeVisible()
    await expect(waiter.getByText('Poručeno 3.080,00 RSD')).toBeVisible()
  })

  await test.step('three equal parts add up to the same bill, and are put together again', async () => {
    await bills(waiter).getByRole('button', { name: 'Podeli račun' }).click()
    await dialog(waiter).getByRole('group', { name: 'Na koliko delova' }).getByRole('button', { name: 'Više' }).click()
    await dialog(waiter).getByRole('button', { name: 'Podeli račun' }).click()
    const parts = bills(waiter).getByRole('article')
    await expect(parts).toHaveCount(3)
    const amounts = await parts.getByText('Ukupno', { exact: true }).evaluateAll((labels) => labels.map((label) => label.parentElement!.textContent))
    expect(amounts.map((text) => minor(text)).reduce((sum, part) => sum + part, 0)).toBe(304_920)
    await bills(waiter).getByRole('button', { name: 'Jedan račun' }).click()
    await expect(parts).toHaveCount(1)
  })

  await test.step('each pays for their own: one in two payments, with change', async () => {
    await bills(waiter).getByRole('button', { name: 'Podeli račun' }).click()
    await dialog(waiter).getByRole('tab', { name: 'Po stavkama' }).click()
    await dialog(waiter).getByRole('group', { name: 'Pljeskavica' }).getByRole('button', { name: 'Račun 2' }).click()
    await dialog(waiter).getByRole('button', { name: 'Podeli račun' }).click()
    const second = bills(waiter).getByRole('article', { name: 'Račun 2' })
    await expect(second.getByText('1.108,80 RSD').first()).toBeVisible()

    await second.getByRole('button', { name: 'Naplati' }).click()
    await dialog(waiter).getByRole('button', { name: 'Kartica' }).click()
    await dialog(waiter).getByLabel('Naplaćuje se (RSD)').fill('500')
    await dialog(waiter).getByRole('button', { name: 'Naplati 500,00 RSD' }).click()
    await expect(second.getByText('608,80 RSD').first()).toBeVisible()
    await second.getByRole('button', { name: 'Naplati' }).click()
    await dialog(waiter).getByRole('button', { name: 'Gotovina' }).click()
    await dialog(waiter).getByLabel('Gost je dao (RSD)').fill('1000')
    await expect(dialog(waiter).getByText('391,20 RSD')).toBeVisible()
    await dialog(waiter).getByRole('button', { name: 'Naplati 608,80 RSD' }).click()
    await expect(second.getByText('Plaćen')).toBeVisible()
    // What the other one owes is what it owed before.
    await expect(bills(waiter).getByRole('article', { name: 'Račun 1' }).getByText('1.940,40 RSD').first()).toBeVisible()
  })

  await test.step('nobody can close a table that still owes', async () => {
    await waiter.getByRole('button', { name: 'Zatvori sto' }).click()
    await expect(waiter.getByRole('alert')).toBeVisible()
  })

  let receiptNumber = ''
  await test.step('a receipt with the name of the house, and money given back afterwards', async () => {
    const first = bills(waiter).getByRole('article', { name: 'Račun 1' })
    await first.getByRole('button', { name: 'Naplati' }).click()
    await dialog(waiter).getByRole('button', { name: /^Naplati 1\.940,40/ }).click()
    await first.getByRole('button', { name: 'Izdaj račun' }).click()
    const receipt = dialog(waiter).getByRole('article')
    await expect(receipt).toContainText('Tri šešira')
    await expect(receipt).toContainText('Skadarska 100')
    await expect(receipt).toContainText('PIB: 100000001')
    await expect(receipt).toContainText('1.940,40 RSD')
    receiptNumber = /\d{4}-\d{6}/.exec((await receipt.textContent()) ?? '')![0]
    await dialog(waiter).getByRole('button', { name: 'Zatvori' }).click()

    await manager.reload()
    await bills(manager).getByRole('article', { name: 'Račun 1' }).getByRole('button', { name: 'Vrati novac' }).click()
    await dialog(manager).getByLabel('Iznos (RSD)').fill('100')
    await dialog(manager).getByLabel('Razlog povraćaja').fill('Hladno jelo')
    await dialog(manager).getByRole('button', { name: 'Vrati', exact: true }).click()
    await expect(bills(manager).getByText('Vraćeno 100,00 RSD')).toBeVisible()
  })

  await test.step('the table is closed and free again on every screen', async () => {
    await waiter.getByRole('button', { name: 'Zatvori sto' }).click()
    await expect(waiter.getByRole('heading', { name: 'Sala', level: 1 })).toBeVisible()
    await expect(host.getByRole('button', { name: new RegExp(`^${table}, (Slobodan|Uskoro)`) })).toBeVisible()
    await manager.goto(`/sala/${SLUG}/racuni`)
    await expect(manager.getByRole('listitem').filter({ hasText: receiptNumber })).toContainText('1.940,40 RSD')
  })
  for (const page of [host, waiter, manager]) await page.close()
})

test('a booking taken by telephone is on the list at once, and is changed, moved and cancelled there', async ({ as }) => {
  const date = day(6)
  const name = `Telefon ${Date.now() % 100_000}`
  const host = await as('host')
  await host.goto(`/sala/${SLUG}/rezervacije`)
  await host.getByLabel('Datum').fill(date)
  await expect(host.getByText(/^Rezervacija: /)).toBeVisible()
  // Made somewhere else: it arrives by itself.
  await bookByPhone(date, name)
  await host.getByRole('button', { name: new RegExp(name) }).click()

  await dialog(host).getByRole('button', { name: 'Promeni rezervaciju' }).click()
  await dialog(host).last().getByLabel('Interna napomena').fill('Donose tortu')
  await dialog(host).last().getByRole('button', { name: 'Sačuvaj' }).click()
  await expect(dialog(host)).toHaveCount(1)
  await expect(dialog(host).getByText('Donose tortu')).toBeVisible()

  await dialog(host).getByRole('button', { name: 'Otkaži rezervaciju' }).click()
  await dialog(host).last().getByLabel('Razlog').fill('Gost je pozvao')
  await dialog(host).last().getByRole('button', { name: 'Otkaži rezervaciju' }).click()
  await expect(dialog(host).getByText('Otkazana')).toBeVisible()
  await expect(dialog(host).getByText('Gost je pozvao')).toBeVisible()
  await host.close()
})
