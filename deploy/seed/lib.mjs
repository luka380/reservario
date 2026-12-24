/** What the seed and the reset share: the demo's accounts, and a patient API client. */

import { randomUUID } from 'node:crypto'

const argument = (name, otherwise) => {
  const index = process.argv.indexOf(name)
  return index === -1 ? otherwise : process.argv[index + 1]
}

export const API = argument('--api', process.env.API_URL ?? 'http://localhost:8080/api')
/** Mailpit, which catches the demo's mail. The seed opens the links in it, as anybody would. */
export const MAIL = argument('--mail', process.env.MAILPIT_URL ?? 'http://localhost:8025')
/**
 * Where the demo's restaurants are. Somewhere else on the globe it is another time of day, which
 * is how the browser tests are run around midnight without waiting for it.
 */
export const TIMEZONE = process.env.DEMO_TIMEZONE ?? 'Europe/Belgrade'

const person = (key, email, password, displayName, phone) => ({ key, email, password, displayName, phone })

/** For local demos only: these passwords are in a public repository. */
export const PEOPLE = {
  owner: person('owner', 'vlasnik@reservario.rs', 'Vlasnik-lozinka-2026', 'Nikola Ilić', '+381601112233'),
  manager: person('manager', 'menadzer@reservario.rs', 'Menadzer-lozinka-2026', 'Jelena Marković', '+381601112234'),
  host: person('host', 'domacin@reservario.rs', 'Domacin-lozinka-2026', 'Marko Petrović', '+381601112235'),
  server: person('server', 'konobar@reservario.rs', 'Konobar-lozinka-2026', 'Ana Jovanović', '+381601112236'),
  server2: person('server2', 'konobar2@reservario.rs', 'Konobar-lozinka-2026', 'Luka Đurić', '+381601112237'),
  bartender: person('bartender', 'sanker@reservario.rs', 'Sanker-lozinka-2026', 'Ivan Stanković', '+381601112238'),
  guest: person('guest', 'gost@example.com', 'Gost-lozinka-2026', 'Petar Nikolić', '+381641234567'),
}

export const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms))

/** Rate limits are there for good reasons, so this waits them out like any decent client. */
export async function call(token, method, path, body, key) {
  for (;;) {
    const response = await fetch(`${API}${path}`, {
      method,
      headers: {
        'Content-Type': 'application/json',
        ...(token ? { Authorization: `Bearer ${token}` } : {}),
        ...(key ? { 'Idempotency-Key': key === true ? randomUUID() : key } : {}),
      },
      body: body === undefined ? undefined : JSON.stringify(body),
    })
    const text = await response.text()
    if (response.status === 429) {
      const seconds = (Number(response.headers.get('retry-after')) || 60) + 1
      console.log(`  asked to slow down; waiting ${seconds} s`)
      await sleep(seconds * 1000)
      continue
    }
    if (!response.ok) {
      const problem = new Error(`${method} ${path} answered ${response.status}: ${text}`)
      problem.status = response.status
      throw problem
    }
    return text ? JSON.parse(text) : null
  }
}

/** Somebody signed in. The token is renewed before it can run out on a slow machine. */
export function as({ email, password }, registered) {
  const lasting = (answer) => ({ ...answer, renewAt: Date.now() + (answer.expiresInSeconds / 2) * 1000 })
  let session = registered && lasting(registered)
  const signIn = async () => {
    session = lasting(await call(null, 'POST', '/auth/login', { email, password }))
  }
  const request = async (method, path, body, key) => {
    if (!session || Date.now() > session.renewAt) await signIn()
    return call(session.accessToken, method, path, body, key)
  }
  return {
    get: (path) => request('GET', path),
    post: (path, body = {}, key) => request('POST', path, body, key),
    put: (path, body) => request('PUT', path, body),
    /** Roles are in the token, so a new role needs a new one. */
    signIn,
    profile: () => session.profile,
  }
}

export const id = (thing) => thing.id.value
export const ref = (value) => ({ value })
export const rsd = (amount) => ({ amountMinor: String(Math.round(amount * 100)), currency: 'RSD' })
export const minor = (money) => Number(money?.amountMinor ?? 0)
export const owed = (bill) => minor(bill.total) - minor(bill.paid)

/** A date in the restaurant's calendar, whatever the clock of this machine says. */
export function day(ahead = 0) {
  const today = new Intl.DateTimeFormat('en-CA', { timeZone: TIMEZONE }).format(new Date())
  const date = new Date(`${today}T12:00:00Z`)
  date.setUTCDate(date.getUTCDate() + ahead)
  return date.toISOString().slice(0, 10)
}
export const dateParts = (iso) => {
  const [year, month, dayOfMonth] = iso.split('-').map(Number)
  return { year, month, day: dayOfMonth }
}
export const clock = (instant) =>
  new Intl.DateTimeFormat('en-GB', { timeZone: TIMEZONE, hour: '2-digit', minute: '2-digit' }).format(new Date(instant))
