import { expect } from '@playwright/test'
import { as, clock, dateParts, id, MAIL } from '../../deploy/seed/lib.mjs'
import { ACCOUNTS, SLUG } from './accounts'

export { API, clock, day } from '../../deploy/seed/lib.mjs'

/** The path of the link in the newest message to [address] that has one like [path]. */
export async function linkFor(address: string, path: string): Promise<string> {
  let link: string | undefined
  await expect(async () => {
    const query = encodeURIComponent(`to:${address}`)
    const found = (await (await fetch(`${MAIL}/api/v1/search?query=${query}`)).json()) as { messages: { ID: string }[] }
    for (const { ID } of found.messages) {
      const { Text } = (await (await fetch(`${MAIL}/api/v1/message/${ID}`)).json()) as { Text: string }
      link ??= new RegExp(`https?://[^/\\s]+(${path}[^\\s]*)`).exec(Text)?.[1]
    }
    expect(link).toBeTruthy()
  }).toPass({ timeout: 30_000 })
  return link!
}

const host = as(ACCOUNTS.host)

interface Booking {
  id: { value: string }
}

/** A booking made on the telephone by the host, somewhere else in the building. */
export async function bookByPhone(date: string, name: string, options: { partySize?: number; at?: string } = {}) {
  const base = `/restaurants/${id(await host.get(`/restaurants/${SLUG}`))}`
  const partySize = options.partySize ?? 2
  const day = (await host.get(`${base}/availability?date=${date}&partySize=${partySize}`)) as { offers?: { seatingAt: string }[] }
  const offer = day.offers?.find((each) => !options.at || clock(each.seatingAt) === options.at)
  if (!offer) throw new Error(`nothing free on ${date}`)
  return host.post(
    `${base}/reservations`,
    { date: dateParts(date), seatingAt: offer.seatingAt, partySize, contactName: name, contactPhone: '+381641110099', source: 'PHONE' },
    true,
  ) as Promise<Booking>
}

/** Gives the tables back, so that there is as much free for the next run. */
export async function cancelBookings(bookings: Booking[]) {
  for (const booking of bookings) await host.post(`/reservations/${booking.id.value}/cancel`, { reason: 'Kraj probe' })
}

/** Publishes the opening hours as the rules have them now, for as far ahead as they go. */
export async function publishHours() {
  const manager = as(ACCOUNTS.manager)
  await manager.post(`/restaurants/${id(await manager.get(`/restaurants/${SLUG}`))}/schedule/materialize?days=60`)
}
