import { expect } from '@playwright/test'
import { as, clock, dateParts, id, MAIL } from '../../deploy/seed/lib.mjs'
import { ACCOUNTS, SLUG } from './accounts'

export { day } from '../../deploy/seed/lib.mjs'
export { API } from '../../deploy/seed/lib.mjs'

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

/** A booking made on the telephone by the host, somewhere else in the building. */
export async function bookByPhone(date: string, name: string, options: { partySize?: number; at?: string } = {}) {
  const base = `/restaurants/${id(await host.get(`/restaurants/${SLUG}`))}`
  const partySize = options.partySize ?? 2
  const { offers = [] } = await host.get(`${base}/availability?date=${date}&partySize=${partySize}`)
  const offer = offers.find((each: { seatingAt: string }) => !options.at || clock(each.seatingAt) === options.at)
  expect(offer, `nothing free on ${date}`).toBeTruthy()
  return host.post(
    `${base}/reservations`,
    { date: dateParts(date), seatingAt: offer.seatingAt, partySize, contactName: name, contactPhone: '+381641110099', source: 'PHONE' },
    true,
  )
}
