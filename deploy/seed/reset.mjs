#!/usr/bin/env node
/**
 * Clears the tables of the demo restaurant: settles what is owed, closes every table and
 * finishes every party still seated. For a demo, or a run of the browser tests, that has to
 * start from an empty room.
 *
 *   node deploy/seed/reset.mjs [--api http://localhost:8080/api]
 */

import { PEOPLE, as, day, id, owed } from './lib.mjs'
import { KAFANA } from './restaurants.mjs'

const owner = as(PEOPLE.owner)
const restaurant = await owner.get(`/restaurants/${KAFANA.details.slug}`)
const base = `/restaurants/${id(restaurant)}`

const { sessions = [] } = await owner.get(`${base}/sessions`)
for (const session of sessions) {
  const at = `${base}/sessions/${id(session)}`
  const { bills = [] } = await owner.get(`${at}/bills`)
  for (const bill of bills) {
    if (owed(bill) <= 0) continue
    const amount = { amountMinor: String(owed(bill)), currency: bill.total.currency }
    await owner.post(`${base}/bills/${id(bill)}/payments`, { method: 'CASH', amount, tendered: amount }, true)
  }
  await owner.post(`${at}/close`)
}

let seated = 0
for (const date of [day(-1), day()]) {
  const { reservations = [] } = await owner.get(`${base}/reservations?date=${date}`)
  for (const reservation of reservations.filter((candidate) => candidate.status === 'SEATED')) {
    // The till may have let them go in the meantime, which is what this was after.
    await owner.post(`/reservations/${id(reservation)}/complete`).catch((failure) => {
      if (failure.status !== 409) throw failure
    })
    seated++
  }
}
console.log(`closed ${sessions.length} tables and saw off ${seated} parties at ${restaurant.name}`)
