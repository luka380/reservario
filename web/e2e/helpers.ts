import { expect, type APIRequestContext, type APIResponse, type Page } from '@playwright/test'
import { ACCOUNTS, SLUG } from './accounts'

const API = 'http://localhost:8080/api'

export async function expectSignedIn(page: Page) {
  await expect(page.getByRole('button', { name: 'Odjava' })).toBeVisible({ timeout: 20_000 })
}

/**
 * A date in the restaurant's own calendar, [daysAhead] from now.
 *
 * Tomorrow rather than today for anything that books. A suite that assumes the restaurant is
 * open at the moment it runs passes in the afternoon and fails at midnight, and the failure
 * says nothing about the code.
 */
export function businessDate(daysAhead = 0): string {
  const now = new Date(new Date().toLocaleString('en-US', { timeZone: 'Europe/Belgrade' }))
  now.setDate(now.getDate() + daysAhead)
  return `${now.getFullYear()}-${String(now.getMonth() + 1).padStart(2, '0')}-${String(now.getDate()).padStart(2, '0')}`
}

/** An access token, waiting out the five-a-minute limit on signing in rather than failing on it. */
async function accessToken(request: APIRequestContext, role: keyof typeof ACCOUNTS): Promise<string> {
  for (;;) {
    const response = await request.post(`${API}/auth/login`, { data: ACCOUNTS[role] })
    if (response.status() !== 429) {
      expect(response.ok(), await response.text()).toBeTruthy()
      return ((await response.json()) as { accessToken: string }).accessToken
    }
    const seconds = Number(response.headers()['retry-after'] ?? 60)
    await new Promise((resolve) => setTimeout(resolve, (seconds + 1) * 1000))
  }
}

/**
 * Books straight against the API, as another device in the building would.
 *
 * Takes a time the server actually offers rather than inventing one. "Now plus forty
 * minutes" fails outside service hours, which is the restaurant being right and the test
 * being wrong — and it made the suite pass or fail depending on the hour it was run.
 *
 * Null when [choose] finds nothing it can use among the offers for that day.
 */
export async function bookThroughApi(
  request: APIRequestContext,
  booking: {
    as: keyof typeof ACCOUNTS
    date: string
    contactName: string
    choose: (seatingTimes: string[]) => string | undefined
  },
): Promise<APIResponse | null> {
  const restaurant = (await (await request.get(`${API}/restaurants/${SLUG}`)).json()) as { id: { value: string } }
  const base = `${API}/restaurants/${restaurant.id.value}`

  const offered = await request.get(`${base}/availability?date=${booking.date}&partySize=2`)
  const { offers = [] } = (await offered.json()) as { offers?: { seatingAt: string }[] }
  const seatingAt = booking.choose(offers.map((offer) => offer.seatingAt))
  if (!seatingAt) return null

  const [year, month, day] = booking.date.split('-').map(Number)
  return request.post(`${base}/reservations`, {
    headers: {
      Authorization: `Bearer ${await accessToken(request, booking.as)}`,
      'Idempotency-Key': crypto.randomUUID(),
    },
    data: {
      date: { year, month, day },
      seatingAt,
      partySize: 2,
      contactName: booking.contactName,
      contactPhone: '+381641110099',
      source: booking.as === 'guest' ? 'WEB' : 'PHONE',
    },
  })
}
