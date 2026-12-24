#!/usr/bin/env node
/**
 * Fills an empty stack with two restaurants, their staff, and two weeks of bookings.
 *
 * Everything goes through the public API as the people concerned: the owner confirms an
 * address, opens a restaurant and hires, the staff seat people and take their money. So the
 * history it leaves is a real one, and a broken permission shows up here first.
 *
 *   node deploy/seed/seed.mjs [--api http://localhost:8080/api] [--mail http://localhost:8025]
 *
 * It can be run again: what exists is left as it is, and missing bookings are added.
 */

import { API, MAIL, PEOPLE, as, call, clock, dateParts, day, id, minor, owed, ref, rsd, sleep } from './lib.mjs'
import { BISTRO, GUESTS, KAFANA, REQUESTS } from './restaurants.mjs'

/** Registers somebody, or finds that they are here already, and confirms their address. */
async function join(person) {
  const { email, password, displayName, phone } = person
  let session
  try {
    session = as(person, await call(null, 'POST', '/auth/register', { email, password, displayName, phone }))
  } catch (failure) {
    if (failure.status !== 409) throw failure
    session = as(person)
    await session.signIn()
  }
  if (!session.profile().emailVerified) await call(null, 'POST', '/auth/email/verify', { token: await tokenFor(email) })
  return session
}

async function tokenFor(email) {
  for (let attempt = 0; attempt < 60; attempt++) {
    const found = await (await fetch(`${MAIL}/api/v1/search?query=${encodeURIComponent(`to:${email}`)}`)).json()
    for (const { ID } of found.messages ?? []) {
      const { Text } = await (await fetch(`${MAIL}/api/v1/message/${ID}`)).json()
      const link = /\/potvrda-emaila#([\w-]+)/.exec(Text)
      if (link) return link[1]
    }
    await sleep(500)
  }
  throw new Error(`no confirmation email for ${email} arrived at ${MAIL}`)
}

/** The restaurant if there is one, or a new one with everything it needs to open its doors. */
async function open(owner, plan) {
  const { slug } = plan.details
  const existing = (await owner.get('/restaurants/mine')).restaurants?.find((restaurant) => restaurant.slug === slug)
  if (existing?.status === 'ACTIVE') {
    console.log(`${existing.name} is already open`)
    return existing
  }
  await owner.signIn() // The token says whether the address is confirmed.
  const restaurant = existing ?? (await owner.post('/restaurants', plan.details))
  const base = `/restaurants/${id(restaurant)}`
  await becomeOwner(owner, id(restaurant))
  await furnish(owner, base, plan)
  await schedule(owner, base, plan)
  await writeMenu(owner, base, plan.menu)
  if (plan.serviceChargePercent) await owner.put(`${base}/billing-settings`, { serviceChargePercent: plan.serviceChargePercent })
  const opened = await publish(owner, base, plan)
  console.log(`${restaurant.name} is open`)
  return opened
}

/** The role follows from the restaurant, through Kafka, so it takes a moment. */
async function becomeOwner(owner, restaurantId) {
  for (let attempt = 0; attempt < 30; attempt++) {
    const mine = owner.profile().scopes?.find((scope) => scope.restaurantId?.value === restaurantId)
    if (mine?.roles.includes('OWNER')) return
    await sleep(2000)
    await owner.signIn()
  }
  throw new Error('the owner never received their role')
}

async function furnish(owner, base, { areas, combinations, sections }) {
  const before = await owner.get(`${base}/floor-plan`)
  const known = (list, field, value) => {
    const found = list?.find((item) => item[field] === value)
    return found && { id: found.id }
  }
  const tables = {}
  for (const [index, { tables: inside, ...area }] of areas.entries()) {
    const saved = await owner.put(`${base}/areas`, { ...known(before.areas, 'name', area.name), ...area, displayOrder: index + 1 })
    for (const table of inside) {
      tables[table.label] = await owner.put(`${base}/tables`, {
        ...known(before.tables, 'label', table.label),
        ...table,
        areaId: saved.id,
        combinable: table.shape !== 'BAR',
      })
    }
  }
  for (const { label, tables: labels, seatsMin, seatsMax } of combinations) {
    await owner.put(`${base}/combinations`, {
      ...known(before.combinations, 'label', label),
      label,
      seatsMin,
      seatsMax,
      autoAssignable: true,
      tableUnitIds: labels.map((name) => tables[name].units[0].id),
    })
  }
  for (const { name, color, tables: labels } of sections) {
    await owner.put(`${base}/sections`, { name, color, tableIds: labels.map((label) => tables[label].id) })
  }
}

async function schedule(owner, base, { rules, turnTimes }) {
  const { plans } = await owner.get(`${base}/schedule/plans`)
  const plan = plans?.[0] ?? (await owner.put(`${base}/schedule/plans`, { name: 'Redovan raspored', priority: 10, status: 'ACTIVE' }))
  if (!plan.rules?.length) {
    for (const { newYearsEve, ...rule } of rules) {
      const specificDate = newYearsEve ? { specificDate: { year: Number(day().slice(0, 4)), month: 12, day: 31 } } : {}
      await owner.put(`${base}/schedule/plans/${id(plan)}/rules`, { ...rule, ...specificDate })
    }
  }
  await owner.put(`${base}/schedule/turn-times`, { bands: turnTimes })
  await owner.post(`${base}/schedule/materialize?days=60`)
}

async function writeMenu(owner, base, menu) {
  const taxes = []
  for (const rate of menu.taxRates) taxes.push(await owner.put(`${base}/menu/tax-rates`, rate))
  const groups = {}
  for (const { options, ...group } of menu.modifiers) {
    groups[group.name] = await owner.put(`${base}/menu/modifier-groups`, {
      ...group,
      options: options.map(([name, price], index) => ({ name, priceDelta: rsd(price), displayOrder: index + 1 })),
    })
  }
  const card = await owner.put(`${base}/menu`, { name: menu.name, status: 'ACTIVE' })
  const regular = await owner.put(`${base}/menu/price-lists`, { name: 'Redovne cene', priority: 10, status: 'ACTIVE' })
  const happyHour = menu.happyHour && (await owner.put(`${base}/menu/price-lists`, { ...menu.happyHour, status: 'ACTIVE' }))
  const price = (item, list, amount) =>
    owner.post(`${base}/menu/prices`, { menuItemId: item.id, priceListId: list.id, amount: rsd(amount) })

  for (const [place, [name, prepStation, items]] of menu.sections.entries()) {
    const section = await owner.put(`${base}/menu/${id(card)}/sections`, { name, displayOrder: place + 1 })
    for (const [index, [dish, description, amount, cheaper, modifiers = [], allergens = []]] of items.entries()) {
      const item = await owner.put(`${base}/menu/items`, {
        sectionId: section.id,
        name: dish,
        description,
        allergens,
        prepStation,
        displayOrder: index + 1,
        taxRateId: taxes[0].id,
        modifierGroupIds: modifiers.map((group) => groups[group].id),
      })
      await price(item, regular, amount)
      if (cheaper) await price(item, happyHour, cheaper)
    }
  }
}

async function publish(owner, base, { taxNumber }) {
  const { version } = await owner.get(base)
  return owner.put(base, { status: 'ACTIVE', taxNumber, expectedVersion: version })
}

/** Found by their address, given a role, and put on the staff list, as the staff screen does it. */
async function hire(owner, base, people) {
  const { staff = [] } = await owner.get(`${base}/staff`)
  for (const [person, role] of people) {
    if (staff.some((member) => member.displayName === person.displayName)) continue
    const user = await owner.post(`${base}/users/lookup`, { email: person.email })
    await owner.put(`${base}/staff`, { userId: user.id, displayName: person.displayName, position: role })
    await owner.post(`${base}/users/roles`, { userId: user.id, roleKey: role })
  }
}

/** Everybody works the evening, for a week. */
async function rota(owner, base) {
  const { staff = [] } = await owner.get(`${base}/staff`)
  for (let ahead = 0; ahead < 7; ahead++) {
    const date = day(ahead)
    const { shifts = [] } = await owner.get(`${base}/roster?date=${date}`)
    if (shifts.length > 0) continue
    const open = (await owner.get(`${base}/days?from=${date}&to=${date}`)).days?.[0]?.windows?.at(-1)
    if (!open) continue
    const startsAt = new Date(new Date(open.opensAt).getTime() - 60 * 60_000).toISOString()
    for (const member of staff) {
      await owner.post(`${base}/shifts`, { staffId: member.id, businessDate: dateParts(date), startsAt, endsAt: open.closesAt, position: member.position })
    }
    await owner.post(`${base}/shifts/publish?date=${date}`)
  }
}

/**
 * Bookings spread over the days, at times the restaurant really offers, so it does not matter
 * at what hour this runs. A day that already has some is left alone.
 */
async function fill(host, base, days, perDay) {
  let made = 0
  let turn = 0
  for (let ahead = 0; ahead < days; ahead++) {
    const date = day(ahead)
    const taken = (await host.get(`${base}/reservations?date=${date}`)).reservations ?? []
    if (taken.some((reservation) => reservation.source === 'PHONE')) continue
    for (let count = 0; count < perDay(ahead); count++, turn++) {
      const partySize = [2, 4, 2, 6, 3, 2, 5, 4, 8][turn % 9]
      const { offers = [] } = await host.get(`${base}/availability?date=${date}&partySize=${partySize}`)
      const evening = offers.filter((offer) => clock(offer.seatingAt) >= '18:00')
      const choice = (turn % 4 === 0 ? offers : evening.length ? evening : offers).at((turn * 7) % Math.max(1, evening.length || offers.length))
      if (!choice) break
      const name = GUESTS[turn % GUESTS.length]
      await host.post(
        `${base}/reservations`,
        {
          date: dateParts(date),
          seatingAt: choice.seatingAt,
          partySize,
          contactName: name,
          contactPhone: `+38164555${String(1000 + (turn % GUESTS.length))}`,
          guestNote: REQUESTS[turn % REQUESTS.length],
          source: 'PHONE',
        },
        true,
      )
      made++
    }
  }
  console.log(`  ${made} bookings over ${days} days`)
}

/** The demo guest's own table for tomorrow, so that "my bookings" has something in it. */
async function bookFor(guest, base) {
  const mine = (await guest.get('/me/reservations')).reservations ?? []
  if (mine.some((reservation) => reservation.status === 'CONFIRMED')) return
  for (let ahead = 1; ahead < 5; ahead++) {
    const date = day(ahead)
    const { offers = [] } = await guest.get(`${base}/availability?date=${date}&partySize=2`)
    const choice = offers.find((offer) => clock(offer.seatingAt) >= '19:00')
    if (!choice) continue
    const { displayName: contactName, phone: contactPhone, email: contactEmail } = PEOPLE.guest
    await guest.post(
      `${base}/reservations`,
      { date: dateParts(date), seatingAt: choice.seatingAt, partySize: 2, contactName, contactPhone, contactEmail, source: 'WEB' },
      true,
    )
    return
  }
}

const ORDERS = [
  [['Ćevapi', 2], ['Srpska salata', 1], ['Domaće vino', 2]],
  [['Karađorđeva šnicla', 3], ['Pomfrit', 2], ['Točeno pivo', 3], ['Palačinke sa orasima', 2]],
  [['Ražnjići', 2], ['Ajvar', 1], ['Rakija šljivovica', 3]],
  [['Pljeskavica', 4], ['Šopska salata', 2], ['Mineralna voda', 4], ['Domaća kafa', 4]],
  [['Pršuta', 1], ['Kajmak', 1], ['Točeno pivo', 2]],
]

/** Which of [ORDERS] get a tenth off: one that has paid, and one that is still at the table. */
const REGULARS = [1, 4]

/** Walk-ins who ate and paid, and two parties still at their tables. */
async function serve(host, server, manager, base) {
  // Until five in the morning it is still last night to the restaurant.
  const today = clock(new Date()) < '05:00' ? [day(-1), day()] : [day()]
  for (const date of today) {
    const { receipts = [] } = await server.get(`${base}/receipts?date=${date}`)
    if (receipts.length > 0) return
  }
  const dishes = ((await server.get(`${base}/menu`)).sections ?? []).flatMap((section) => section.items ?? [])
  const { tables } = await host.get(`${base}/floor-plan`)
  const free = ['S9', 'S10', 'B8', 'K1', 'K2']
  let served = 0
  for (const [index, order] of ORDERS.entries()) {
    const table = tables.find((candidate) => candidate.label === free[index])
    try {
      const party = await host.post(`${base}/walk-ins`, { tableUnitIds: [table.units[0].id], partySize: Math.min(table.seatsMax, order[0][1]), name: GUESTS[index + 12] }, true)
      const session = await sessionOf(server, base, id(party))
      await server.post(
        `${session}/lines`,
        {
          lines: order.map(([name, quantity], place) => {
            const dish = dishes.find((item) => item.name === name)
            const required = (dish.modifierGroups ?? []).filter((group) => group.minSelect > 0)
            return { menuItemId: dish.id, quantity: String(quantity), courseNo: place === 0 ? 1 : 2, modifierOptionIds: required.map((group) => group.options[1].id) }
          }),
        },
        true,
      )
      await server.post(`${session}/courses/1/fire`)
      if (REGULARS.includes(index)) await discount(manager, session, '10', 'Stalni gosti')
      if (index < 3) {
        await settle(server, base, session, index % 2 ? 'CASH' : 'CARD')
        served++
      }
    } catch (failure) {
      console.log(`  nobody at ${free[index]} today: ${String(failure).split('\n')[0]}`)
    }
  }
  console.log(`  ${served} tables have eaten and paid`)
}

/** The till opens a table by itself when somebody sits down, a moment later. */
async function sessionOf(server, base, reservationId) {
  for (let attempt = 0; attempt < 60; attempt++) {
    const { sessions = [] } = await server.get(`${base}/sessions`)
    const found = sessions.find((session) => session.reservationId?.value === reservationId)
    if (found) return `${base}/sessions/${id(found)}`
    await sleep(500)
  }
  throw new Error('the till never opened the table')
}

async function discount(manager, session, percent, reason) {
  const { bills } = await manager.get(`${session}/bills`)
  await manager.post(`${session}/bills/${id(bills[0])}/discount`, { kind: 'PERCENT', value: percent, reason }, true)
}

async function settle(server, base, session, method) {
  const { bills } = await server.get(`${session}/bills`)
  for (const bill of bills) {
    const amount = { amountMinor: String(owed(bill)), currency: bill.total.currency }
    await server.post(`${base}/bills/${id(bill)}/payments`, { method, amount, ...(method === 'CASH' ? { tendered: rsd(Math.ceil(minor(amount) / 100_000) * 1000) } : {}) }, true)
    await server.post(`${base}/bills/${id(bill)}/receipt`, {}, true)
  }
  await server.post(`${session}/close`)
}

async function main() {
  console.log(`seeding ${API}`)
  const owner = await join(PEOPLE.owner)
  for (const person of [PEOPLE.manager, PEOPLE.host, PEOPLE.server, PEOPLE.server2, PEOPLE.bartender]) await join(person)
  const guest = await join(PEOPLE.guest)

  const kafana = `/restaurants/${id(await open(owner, KAFANA))}`
  await hire(owner, kafana, [
    [PEOPLE.manager, 'MANAGER'],
    [PEOPLE.host, 'HOST'],
    [PEOPLE.server, 'SERVER'],
    [PEOPLE.server2, 'SERVER'],
    [PEOPLE.bartender, 'BARTENDER'],
  ])
  await rota(owner, kafana)

  const host = as(PEOPLE.host)
  await fill(host, kafana, 14, (ahead) => (ahead === 0 ? 7 : ahead < 7 ? 5 : 2))
  await bookFor(guest, kafana)
  await serve(host, as(PEOPLE.server), as(PEOPLE.manager), kafana)

  await open(owner, BISTRO)

  console.log('\nsign in as:')
  for (const { key, email, password } of Object.values(PEOPLE)) console.log(`  ${key.padEnd(10)} ${email.padEnd(24)} ${password}`)
}

main().catch((failure) => {
  console.error(String(failure))
  process.exit(1)
})
