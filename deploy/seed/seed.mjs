#!/usr/bin/env node
/**
 * Fills an empty stack with a restaurant worth demonstrating.
 *
 * Everything here goes through the public API, as a signed-in person would — so running it
 * also exercises the gateway, the permissions and the contracts end to end. The single
 * exception is the first ADMIN grant, which is a SQL statement on purpose: an API that let
 * an anonymous caller make themselves an administrator would be a hole, not a convenience.
 *
 *   node deploy/seed/seed.mjs [--api http://localhost:8080/api]
 */

import { execFile } from 'node:child_process'
import { promisify } from 'node:util'

const run = promisify(execFile)
const API = argOf('--api') ?? 'http://localhost:8080/api'

const OWNER = { email: 'vlasnik@reservario.rs', password: 'Vlasnik-lozinka-2026', displayName: 'Nikola Ilić', phone: '+381601112233' }
const MANAGER = { email: 'menadzer@reservario.rs', password: 'Menadzer-lozinka-2026', displayName: 'Jelena Marković', phone: '+381601112234' }
const HOST = { email: 'domacin@reservario.rs', password: 'Domacin-lozinka-2026', displayName: 'Marko Petrović', phone: '+381601112235' }
const SERVER = { email: 'konobar@reservario.rs', password: 'Konobar-lozinka-2026', displayName: 'Ana Jovanović', phone: '+381601112236' }
const GUEST = { email: 'gost@example.com', password: 'Gost-lozinka-2026', displayName: 'Petar Nikolić', phone: '+381641234567' }

function argOf(name) {
  const index = process.argv.indexOf(name)
  return index === -1 ? undefined : process.argv[index + 1]
}

const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms))

/**
 * A caller that keeps its own token, so several roles can act in one script.
 *
 * Waits out a 429 rather than failing. Signing in is limited to five attempts a minute, and
 * this script legitimately creates five accounts — the limiter is right and the script is
 * the one that has to be patient. Respecting `Retry-After` is also what any decent client
 * would do, so the seed behaves like one.
 */
function client(token) {
  return async function call(method, path, body, extraHeaders = {}) {
    for (let attempt = 0; ; attempt++) {
      const response = await fetch(`${API}${path}`, {
        method,
        headers: {
          'Content-Type': 'application/json',
          ...(token ? { Authorization: `Bearer ${token}` } : {}),
          ...extraHeaders,
        },
        body: body === undefined ? undefined : JSON.stringify(body),
      })
      const text = await response.text()

      if (response.status === 429 && attempt < 3) {
        const wait = (Number(response.headers.get('retry-after')) || 60) + 1
        process.stdout.write(`  rate limited, waiting ${wait}s\n`)
        await sleep(wait * 1000)
        continue
      }
      if (!response.ok) throw new Error(`${method} ${path} → ${response.status}\n${text}`)
      return text ? JSON.parse(text) : null
    }
  }
}

const anon = client(null)

async function signUp(person) {
  try {
    return await anon('POST', '/auth/register', person)
  } catch (failure) {
    // Re-running the seed should be harmless; an existing account just signs in instead.
    if (!String(failure).includes('409') && !String(failure).includes('ALREADY_EXISTS')) throw failure
    return anon('POST', '/auth/login', { email: person.email, password: person.password })
  }
}

/**
 * Grants the first administrator.
 *
 * The only step that reaches past the API. Everything after it is done as that person,
 * through the same endpoints the web client uses.
 */
async function grantAdmin(userId) {
  const sql = `
    INSERT INTO user_role_assignment (id, user_id, role_id, scope_type, scope_id, granted_by, granted_at)
    SELECT gen_random_uuid(), '${userId}', r.id, 'GLOBAL', NULL, NULL, now()
    FROM role r WHERE r.key = 'ADMIN'
    ON CONFLICT DO NOTHING;`
  await run('docker', [
    'compose', '-f', 'deploy/docker-compose.yml', 'exec', '-T', 'postgres',
    'psql', '-U', 'reservario_app', '-d', 'reservario_identity', '-c', sql,
  ])
}

const iso = (date) => date.toISOString()
const at = (dayOffset, hour, minute = 0) => {
  const date = new Date()
  date.setDate(date.getDate() + dayOffset)
  date.setHours(hour, minute, 0, 0)
  return date
}

async function main() {
  console.log(`seeding ${API}`)

  const ownerSession = await signUp(OWNER)
  await grantAdmin(ownerSession.profile.id.value)
  // The token was minted before the grant, so it has to be re-issued to carry it.
  const admin = client((await anon('POST', '/auth/login', { email: OWNER.email, password: OWNER.password })).accessToken)

  const restaurant = await admin('POST', '/restaurants', {
    slug: 'tri-sesira',
    name: 'Tri šešira',
    description: 'Kafana na Skadarliji, od 1864.',
    timezone: 'Europe/Belgrade',
    currency: 'RSD',
    phone: '+381 11 2247 501',
    email: 'rezervacije@trisesira.rs',
    addressLine: 'Skadarska 29',
    city: 'Beograd',
    bookingHorizonDays: 60,
    minPartySize: 1,
    maxPartySize: 12,
  }).catch(async (failure) => {
    if (!String(failure).includes('409')) throw failure
    return admin('GET', '/restaurants/tri-sesira')
  })
  const id = restaurant.id.value
  console.log(`restaurant ${restaurant.name} (${id})`)

  // ---- the room -------------------------------------------------------------
  // Read what is already there first. `PUT` without an id *creates*, which is the API being
  // explicit rather than clever — so re-running this script has to supply the ids itself,
  // or a second run doubles the dining room.
  const existingPlan = await admin('GET', `/restaurants/${id}/floor-plan`)
  const areaIdByName = Object.fromEntries(existingPlan.areas.map((a) => [a.name, a.id.value]))
  const tableIdByLabel = Object.fromEntries(existingPlan.tables.map((table) => [table.label, table.id.value]))

  const areas = {}
  for (const [name, indoor, order] of [['Glavna sala', true, 1], ['Bašta', false, 2]]) {
    areas[name] = await admin('PUT', `/restaurants/${id}/areas`, {
      ...(areaIdByName[name] ? { id: { value: areaIdByName[name] } } : {}),
      name,
      displayOrder: order,
      indoor,
      smoking: !indoor,
    })
  }

  const layout = [
    ['Glavna sala', 'S1', 2, 2, 60, 60, 'ROUND', false],
    ['Glavna sala', 'S2', 2, 4, 200, 60, 'SQUARE', false],
    ['Glavna sala', 'S3', 2, 4, 340, 60, 'SQUARE', false],
    ['Glavna sala', 'S4', 4, 6, 60, 200, 'RECTANGLE', true],
    ['Glavna sala', 'S5', 4, 6, 240, 200, 'RECTANGLE', true],
    ['Glavna sala', 'S6', 6, 12, 60, 340, 'RECTANGLE', true],
    ['Bašta', 'B1', 2, 4, 520, 60, 'SQUARE', false],
    ['Bašta', 'B2', 2, 4, 660, 60, 'SQUARE', false],
    ['Bašta', 'B3', 4, 8, 520, 200, 'RECTANGLE', true],
    ['Bašta', 'B4', 2, 2, 660, 200, 'ROUND', false],
  ]
  for (const [area, label, min, max, x, y, shape, divisible] of layout) {
    await admin('PUT', `/restaurants/${id}/tables`, {
      ...(tableIdByLabel[label] ? { id: { value: tableIdByLabel[label] } } : {}),
      areaId: { value: areas[area].id.value },
      label,
      seatsMin: min,
      seatsMax: max,
      shape,
      posX: x,
      posY: y,
      width: shape === 'RECTANGLE' ? 150 : 100,
      height: 100,
      rotation: 0,
      combinable: true,
      divisible,
    })
  }
  console.log(`${layout.length} tables in ${Object.keys(areas).length} areas`)

  // ---- when it is open ------------------------------------------------------
  const existingPlans = await admin('GET', `/restaurants/${id}/schedule/plans`)
  const previous = existingPlans.plans.find((candidate) => candidate.name === 'Redovan raspored')
  const plan = await admin('PUT', `/restaurants/${id}/schedule/plans`, {
    ...(previous ? { id: { value: previous.id.value } } : {}),
    name: 'Redovan raspored',
    priority: 10,
    status: 'ACTIVE',
  })
  // Rules are replaced wholesale rather than added to, for the same reason.
  const ruleIdFor = (recurrence, mask) =>
    previous?.rules.find((rule) => rule.recurrence === recurrence && (mask === undefined || rule.weekdayMask === mask))
      ?.id?.value

  const services = (mode) => [
    { name: 'Ručak', opensAt: '12:00', closesAt: '16:00', slotMode: mode, slotIntervalMinutes: 30, lastSeatingMinutesBeforeClose: 60, displayOrder: 1 },
    { name: 'Večera', opensAt: '18:00', closesAt: '23:30', slotMode: mode, slotIntervalMinutes: 15, lastSeatingMinutesBeforeClose: 90, displayOrder: 2 },
  ]

  // Weekdays run fixed sittings; the weekend lets guests pick any quarter hour. Same
  // mechanism, one field different — which is the flexibility this system exists for.
  const weekdayRule = ruleIdFor('WEEKLY', 0b0011111)
  await admin('PUT', `/restaurants/${id}/schedule/plans/${plan.id.value}/rules`, {
    ...(weekdayRule ? { id: { value: weekdayRule } } : {}),
    recurrence: 'WEEKLY',
    weekdayMask: 0b0011111,
    priority: 10,
    windows: services('FIXED'),
  })
  const weekendRule = ruleIdFor('WEEKLY', 0b1100000)
  await admin('PUT', `/restaurants/${id}/schedule/plans/${plan.id.value}/rules`, {
    ...(weekendRule ? { id: { value: weekendRule } } : {}),
    recurrence: 'WEEKLY',
    weekdayMask: 0b1100000,
    priority: 20,
    windows: services('FLEXIBLE'),
  })

  const newYear = at(0, 0)
  const dateRule = ruleIdFor('DATE')
  await admin('PUT', `/restaurants/${id}/schedule/plans/${plan.id.value}/rules`, {
    ...(dateRule ? { id: { value: dateRule } } : {}),
    recurrence: 'DATE',
    specificDate: { year: newYear.getFullYear(), month: 12, day: 31 },
    priority: 100,
    note: 'Doček Nove godine — jedan termin u 20:00',
    windows: [
      { name: 'Doček', opensAt: '20:00', closesAt: '23:59', slotMode: 'FIXED', slotIntervalMinutes: 240, lastSeatingMinutesBeforeClose: 180, displayOrder: 1 },
    ],
  })

  await admin('PUT', `/restaurants/${id}/schedule/turn-times`, {
    bands: [
      { minParty: 1, maxParty: 2, minutes: 90 },
      { minParty: 3, maxParty: 4, minutes: 120 },
      { minParty: 5, maxParty: 12, minutes: 150 },
    ],
  })

  const applied = await admin('POST', `/restaurants/${id}/schedule/materialize?days=60`)
  console.log(`schedule: ${applied.created} days created, ${applied.updated} updated`)

  // ---- what is on the menu ---------------------------------------------------
  const existingMenu = await admin('GET', `/restaurants/${id}/menu?includeUnavailable=true`).catch(() => null)
  const sectionIdByName = Object.fromEntries((existingMenu?.sections ?? []).map((s) => [s.name, s.id.value]))
  const itemIdByName = Object.fromEntries(
    (existingMenu?.sections ?? []).flatMap((s) => s.items.map((item) => [item.name, item.id.value])),
  )

  const tax = await admin('PUT', `/restaurants/${id}/menu/tax-rates`, { name: 'Opšta stopa', percent: '20', isDefault: true })
  const menu = await admin('PUT', `/restaurants/${id}/menu`, {
    ...(existingMenu?.id ? { id: { value: existingMenu.id.value } } : {}),
    name: 'Stalni jelovnik',
    status: 'ACTIVE',
  })
  const priceList = await admin('PUT', `/restaurants/${id}/menu/price-lists`, { name: 'Redovne cene', priority: 10 })

  const sections = {}
  for (const [name, order] of [['Predjela', 1], ['Roštilj', 2], ['Prilozi', 3], ['Deserti', 4], ['Piće', 5]]) {
    sections[name] = await admin('PUT', `/restaurants/${id}/menu/${menu.id.value}/sections`, {
      ...(sectionIdByName[name] ? { id: { value: sectionIdByName[name] } } : {}),
      name,
      displayOrder: order,
    })
  }

  const doneness = await admin('PUT', `/restaurants/${id}/menu/modifier-groups`, {
    name: 'Pečenje',
    minSelect: 1,
    maxSelect: 1,
    options: [
      { name: 'Slabije pečeno', priceDelta: { amountMinor: '0', currency: 'RSD' } },
      { name: 'Srednje pečeno', priceDelta: { amountMinor: '0', currency: 'RSD' } },
      { name: 'Dobro pečeno', priceDelta: { amountMinor: '0', currency: 'RSD' } },
    ],
  })

  const items = [
    ['Predjela', 'Kajmak', 'Domaći, iz Zlatibora', 48000, []],
    ['Predjela', 'Ajvar', 'Pečen na tiganju', 42000, []],
    ['Predjela', 'Čorba od teletine', '', 52000, []],
    ['Roštilj', 'Ćevapi', 'Deset komada, somun, luk', 98000, []],
    ['Roštilj', 'Pljeskavica', 'Punjena kajmakom', 112000, [doneness.id.value]],
    ['Roštilj', 'Ražnjići', 'Svinjski, uz pomfrit', 104000, [doneness.id.value]],
    ['Roštilj', 'Karađorđeva šnicla', 'Klasika, uz tartar', 138000, []],
    ['Prilozi', 'Pomfrit', '', 32000, []],
    ['Prilozi', 'Srpska salata', '', 38000, []],
    ['Deserti', 'Palačinke sa orasima', '', 46000, []],
    ['Deserti', 'Tufahije', '', 44000, []],
    ['Piće', 'Rakija šljivovica', '0,03 l', 28000, []],
    ['Piće', 'Domaće vino', '0,187 l', 42000, []],
    ['Piće', 'Voda', '0,33 l', 18000, []],
  ]

  for (const [section, name, description, price, groups] of items) {
    const item = await admin('PUT', `/restaurants/${id}/menu/items`, {
      ...(itemIdByName[name] ? { id: { value: itemIdByName[name] } } : {}),
      sectionId: { value: sections[section].id.value },
      name,
      description,
      taxRateId: { value: tax.id.value },
      modifierGroupIds: groups.map((value) => ({ value })),
      prepStation: section === 'Piće' ? 'BAR' : 'KITCHEN',
    })
    await admin('POST', `/restaurants/${id}/menu/prices`, {
      menuItemId: { value: item.id.value },
      priceListId: { value: priceList.id.value },
      amount: { amountMinor: String(price), currency: 'RSD' },
    })
  }
  console.log(`menu: ${items.length} items in ${Object.keys(sections).length} sections`)

  // ---- who works here --------------------------------------------------------
  const existingStaff = await admin('GET', `/restaurants/${id}/staff?includeInactive=true`).catch(() => ({ staff: [] }))
  const staffIdByName = Object.fromEntries(existingStaff.staff.map((member) => [member.displayName, member.id.value]))

  for (const [person, role, position] of [[MANAGER, 'MANAGER', 'MANAGER'], [HOST, 'HOST', 'HOST'], [SERVER, 'SERVER', 'SERVER']]) {
    const session = await signUp(person)
    await admin('POST', `/restaurants/${id}/users/roles`, {
      userId: { value: session.profile.id.value },
      roleKey: role,
    }).catch((failure) => {
      // Already granted on an earlier run; the assignment is unique per (user, role, scope).
      if (!String(failure).includes('409')) throw failure
    })
    await admin('PUT', `/restaurants/${id}/staff`, {
      ...(staffIdByName[person.displayName] ? { id: { value: staffIdByName[person.displayName] } } : {}),
      userId: { value: session.profile.id.value },
      displayName: person.displayName,
      position,
    })
  }
  console.log('staff: manager, host, server')

  // ---- a few bookings, so the floor is not empty -------------------------------
  const guest = client((await signUp(GUEST)).accessToken)
  const today = at(0, 0)
  const date = { year: today.getFullYear(), month: today.getMonth() + 1, day: today.getDate() }

  let booked = 0
  for (const [hour, minute, party, name, phone, note] of [
    [19, 0, 2, 'Petar Nikolić', '+381641234567', ''],
    [19, 30, 4, 'Milica Đorđević', '+381641234568', 'Sto pored prozora, ako može'],
    [20, 0, 6, 'Stefan Popović', '+381641234569', 'Rođendan'],
    [20, 30, 2, 'Ivana Stojanović', '+381641234570', ''],
    [21, 0, 8, 'Nemanja Kostić', '+381641234571', 'Poslovna večera'],
  ]) {
    // The key names one booking on one day. Without the date, yesterday's key meets today's
    // different body and the gateway refuses it as a reuse — which is the header doing
    // exactly its job, and the seed being careless.
    try {
      const reservation = await guest(
        'POST',
        `/restaurants/${id}/reservations`,
        {
          date,
          seatingAt: iso(at(0, hour, minute)),
          partySize: party,
          contactName: name,
          contactPhone: phone,
          contactEmail: 'gost@example.com',
          guestNote: note,
          source: 'WEB',
        },
        { 'Idempotency-Key': `seed-${iso(today)}-${hour}-${minute}` },
      )
      booked++
      console.log(`  ${String(hour).padStart(2, '0')}:${String(minute).padStart(2, '0')} ${reservation.code} — ${name}, ${party}`)
    } catch (failure) {
      console.log(`  ${String(hour).padStart(2, '0')}:${String(minute).padStart(2, '0')} skipped — ${String(failure).split('\n')[0]}`)
    }
  }

  // ---- the week ahead ---------------------------------------------------------
  //
  // So the day list, the floor and the schedule preview have something in them on whatever
  // day the demo happens to run. Spread thin on purpose: a room that is already full
  // demonstrates nothing, and the point of the demo is to book into it.
  let ahead = 0
  for (const [dayOffset, hour, minute, party, name] of [
    [1, 19, 0, 2, 'Aleksandar Tomić'],
    [1, 20, 30, 5, 'Katarina Vuković'],
    [2, 13, 0, 4, 'Miloš Radovanović'],
    [2, 20, 0, 2, 'Tijana Babić'],
    [3, 19, 30, 6, 'Filip Janković'],
    [4, 12, 30, 3, 'Sara Milošević'],
    [5, 21, 0, 9, 'Đorđe Pavlović'],
    [6, 20, 0, 2, 'Anđela Savić'],
  ]) {
    const when = at(dayOffset, hour, minute)
    try {
      await guest(
        'POST',
        `/restaurants/${id}/reservations`,
        {
          date: { year: when.getFullYear(), month: when.getMonth() + 1, day: when.getDate() },
          seatingAt: iso(when),
          partySize: party,
          contactName: name,
          contactPhone: '+381641239000',
          contactEmail: 'gost@example.com',
          source: dayOffset % 2 === 0 ? 'PHONE' : 'WEB',
        },
        { 'Idempotency-Key': `seed-ahead-${iso(when)}-${hour}-${minute}` },
      )
      ahead++
    } catch {
      // A full evening or a closed day is a fine reason to skip; the room is small.
    }
  }
  console.log(`  ${ahead} booking(s) across the coming week`)

  // ---- an evening that already happened ---------------------------------------
  //
  // The timeline is the feature this project is proudest of, and an empty one demonstrates
  // nothing. So the seed *lives* a few tables rather than inserting rows: book, seat, order,
  // fire, pay, print. Every step goes through the same API a server uses, which means the
  // history it leaves is indistinguishable from a real service — because it is one.
  //
  // Past dates are refused on purpose ("Datum je u prošlosti"), so these are today's lunch
  // sitting, seated early. A host seating an early arrival is ordinary.
  const server = client((await signUp(SERVER)).accessToken)
  const menuNow = await admin('GET', `/restaurants/${id}/menu`)
  const priced = menuNow.sections.flatMap((section) => section.items)
  const find = (name) => priced.find((item) => item.name === name)

  let served = 0
  for (const [hour, minute, party, name, order] of [
    [12, 0, 2, 'Dragan Simić', ['Ćevapi', 'Srpska salata', 'Domaće vino']],
    [12, 30, 4, 'Vesna Lukić', ['Karađorđeva šnicla', 'Pomfrit', 'Palačinke sa orasima']],
    [13, 0, 3, 'Bojan Ristić', ['Ražnjići', 'Ajvar', 'Rakija šljivovica']],
  ]) {
    try {
      const reservation = await guest('POST', `/restaurants/${id}/reservations`, {
        date,
        seatingAt: iso(at(0, hour, minute)),
        partySize: party,
        contactName: name,
        contactPhone: '+381641230000',
        source: 'PHONE',
      }, { 'Idempotency-Key': `seed-history-${iso(today)}-${hour}-${minute}` })

      await server('POST', `/reservations/${reservation.id.value}/seat`)

      const session = await server('POST', `/restaurants/${id}/sessions`, {
        reservationId: { value: reservation.id.value },
        tableUnitIds: reservation.tableUnitIds,
        tableLabels: reservation.tableLabels,
        guestCount: party,
      }, { 'Idempotency-Key': `seed-session-${iso(today)}-${hour}-${minute}` })

      const sessionId = session.id.value
      await server('POST', `/restaurants/${id}/sessions/${sessionId}/lines`, {
        lines: order
          .map((itemName, index) => {
            const item = find(itemName)
            return item && {
              menuItemId: { value: item.id.value },
              quantity: String(index === 0 ? party : 1),
              courseNo: index === 0 ? 1 : 2,
              modifierOptionIds: (item.modifierGroups ?? []).flatMap((group) =>
                group.minSelect > 0 && group.options[0] ? [{ value: group.options[0].id.value }] : [],
              ),
            }
          })
          .filter(Boolean),
      }, { 'Idempotency-Key': `seed-lines-${iso(today)}-${hour}-${minute}` })

      await server('POST', `/restaurants/${id}/sessions/${sessionId}/courses/1/fire`)

      const { bills } = await server('GET', `/restaurants/${id}/sessions/${sessionId}/bills`)
      for (const bill of bills) {
        const outstanding = Number(bill.total.amountMinor) - Number(bill.paid?.amountMinor ?? 0)
        if (outstanding > 0) {
          await server('POST', `/restaurants/${id}/bills/${bill.id.value}/payments`, {
            method: 'CARD',
            amount: { amountMinor: String(outstanding), currency: bill.total.currency },
          }, { 'Idempotency-Key': `seed-pay-${bill.id.value}` })
        }
        const receipt = await server('POST', `/restaurants/${id}/bills/${bill.id.value}/receipt`, {}, {
          'Idempotency-Key': `seed-receipt-${bill.id.value}`,
        })
        console.log(`  served ${name} — račun ${receipt.receiptNumber}`)
      }
      await server('POST', `/restaurants/${id}/sessions/${sessionId}/close`)
      await server('POST', `/reservations/${reservation.id.value}/complete`)
      served++
    } catch (failure) {
      console.log(`  history for ${name} skipped — ${String(failure).split('\n')[0]}`)
    }
  }

  console.log(
    `\nseeded. ${booked} booking(s) tonight, ${ahead} in the coming week, ${served} table(s) already served.`,
  )
  console.log('\nsign in as:')
  for (const [person, what] of [[OWNER, 'owner + admin'], [MANAGER, 'manager'], [HOST, 'host'], [SERVER, 'server'], [GUEST, 'guest']]) {
    console.log(`  ${what.padEnd(14)} ${person.email}  ${person.password}`)
  }
}

main().catch((failure) => {
  console.error(String(failure))
  process.exit(1)
})
