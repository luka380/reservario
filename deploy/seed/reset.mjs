#!/usr/bin/env node
/**
 * Puts the demo restaurant back to a state worth demonstrating from.
 *
 * Closes every open table and settles what is on it. Running the app — by hand or by the
 * end-to-end suite — leaves tables occupied and bills open, and a demo that only works the
 * first time is not a demo. Everything goes through the public API, as a manager would.
 *
 *   node deploy/seed/reset.mjs [--api http://localhost:8080/api]
 */

const API = process.argv.includes('--api') ? process.argv[process.argv.indexOf('--api') + 1] : 'http://localhost:8080/api'
const OWNER = { email: 'vlasnik@reservario.rs', password: 'Vlasnik-lozinka-2026' }
const SLUG = 'tri-sesira'

const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms))

/**
 * The idempotency key names one attempt, not one line of code.
 *
 * An earlier version sent `reset-/auth/login` every run, so the second run replayed the
 * first run's response — including an access token that had long since expired, and a 401
 * on the next call. A key that outlives the action it identifies is worse than none.
 */
async function call(token, method, path, body, idempotencyKey) {
  for (let attempt = 0; ; attempt++) {
    const response = await fetch(`${API}${path}`, {
      method,
      headers: {
        'Content-Type': 'application/json',
        ...(token ? { Authorization: `Bearer ${token}` } : {}),
        ...(idempotencyKey ? { 'Idempotency-Key': idempotencyKey } : {}),
      },
      body: body === undefined ? undefined : JSON.stringify(body),
    })
    const text = await response.text()
    if (response.status === 429 && attempt < 2) {
      await sleep(((Number(response.headers.get('retry-after')) || 60) + 1) * 1000)
      continue
    }
    if (!response.ok) throw new Error(`${method} ${path} → ${response.status}\n${text}`)
    return text ? JSON.parse(text) : null
  }
}

const { accessToken } = await call(null, 'POST', '/auth/login', OWNER)
const restaurant = await call(accessToken, 'GET', `/restaurants/${SLUG}`)
const id = restaurant.id.value

const { sessions } = await call(accessToken, 'GET', `/restaurants/${id}/sessions`)
let closed = 0
for (const session of sessions) {
  const sessionId = session.id.value
  try {
    // Settle anything outstanding, then close. A table cannot be closed owing money, which
    // is the constraint doing its job rather than something to work around.
    const { bills } = await call(accessToken, 'GET', `/restaurants/${id}/sessions/${sessionId}/bills`)
    for (const bill of bills.filter((b) => b.status === 'OPEN')) {
      const outstanding = Number(bill.total.amountMinor) - Number(bill.paid?.amountMinor ?? 0)
      if (outstanding > 0) {
        await call(
          accessToken,
          'POST',
          `/restaurants/${id}/bills/${bill.id.value}/payments`,
          {
            method: 'CASH',
            amount: { amountMinor: String(outstanding), currency: bill.total.currency },
            tendered: { amountMinor: String(outstanding), currency: bill.total.currency },
          },
          // Here a key earns its keep: a retry must not take the money twice. Scoped to the
          // bill, which is the thing being settled exactly once.
          `reset-pay-${bill.id.value}`,
        )
      }
    }
    await call(accessToken, 'POST', `/restaurants/${id}/sessions/${sessionId}/close`)
    closed++
  } catch (failure) {
    console.log(`  could not close ${session.tableLabels.join('+')}: ${String(failure).split('\n')[0]}`)
  }
}

console.log(`reset: closed ${closed} of ${sessions.length} open table(s) at ${restaurant.name}`)
