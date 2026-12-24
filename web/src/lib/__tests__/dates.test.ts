import { describe, expect, it } from 'vitest'
import { addDays, businessDateAt, clockIn, instantAt, todayIn, weekdayOf, type HoursByDate } from '../dates'

const BELGRADE = 'Europe/Belgrade'

describe('dates at the restaurant', () => {
  it('are the restaurant’s, whatever the date is where the reader is', () => {
    const lateInLondon = Date.parse('2026-07-01T22:30:00Z')

    expect(todayIn(BELGRADE, lateInLondon)).toBe('2026-07-02')
    expect(todayIn('Europe/London', lateInLondon)).toBe('2026-07-01')
  })

  it('follow the clocks when they change', () => {
    // The last Sunday of March, when 02:00 becomes 03:00, and of October, when it goes back.
    expect(instantAt('2026-03-28', '19:00', BELGRADE).toISOString()).toBe('2026-03-28T18:00:00.000Z')
    expect(instantAt('2026-03-29', '19:00', BELGRADE).toISOString()).toBe('2026-03-29T17:00:00.000Z')
    expect(instantAt('2026-10-25', '19:00', BELGRADE).toISOString()).toBe('2026-10-25T18:00:00.000Z')
    expect(clockIn(instantAt('2026-10-25', '19:00', BELGRADE), BELGRADE)).toBe('19:00')
  })

  it('count days and not hours across a change of the clocks', () => {
    expect(addDays('2026-03-28', 1)).toBe('2026-03-29')
    expect(addDays('2026-10-24', 2)).toBe('2026-10-26')
    expect(addDays('2026-12-31', 1)).toBe('2027-01-01')
  })

  it('start the week on Monday, as a schedule rule does', () => {
    expect(weekdayOf('2026-09-07')).toBe(0)
    expect(weekdayOf('2026-09-13')).toBe(6)
  })
})

describe('the evening a moment belongs to', () => {
  const hours = (date: string, opensAt: string, closesAt: string): HoursByDate =>
    new Map([[date, { opensAt: Date.parse(opensAt), closesAt: Date.parse(closesAt) }]])
  const eveningOf = (moment: string, open: HoursByDate = new Map()) => {
    const day = todayIn(BELGRADE, Date.parse(moment))
    return businessDateAt(Date.parse(moment), new Map([[addDays(day, -1), {}], ...open]), BELGRADE)
  }

  // The same moments as in RestaurantClockTest, since the services have the same rule.
  it('goes on until five, whether or not the kitchen has closed', () => {
    const untilEleven = hours('2026-09-12', '2026-09-12T10:00:00Z', '2026-09-12T21:00:00Z')

    expect(eveningOf('2026-09-12T22:20:00Z', untilEleven)).toBe('2026-09-12')
    expect(eveningOf('2026-09-13T02:59:59Z')).toBe('2026-09-12')
    expect(eveningOf('2026-09-13T03:00:00Z', untilEleven)).toBe('2026-09-13')
  })

  it('goes on for as long as last night does, and ends when the new day opens early', () => {
    expect(eveningOf('2026-09-13T04:59:00Z', hours('2026-09-12', '2026-09-12T20:00:00Z', '2026-09-13T05:00:00Z'))).toBe('2026-09-12')
    expect(eveningOf('2026-09-13T02:00:00Z', hours('2026-09-13', '2026-09-13T02:00:00Z', '2026-09-13T12:00:00Z'))).toBe('2026-09-13')
  })

  it('begins at midnight on the first day that was published', () => {
    expect(businessDateAt(Date.parse('2026-09-12T22:30:00Z'), new Map([['2026-09-13', {}]]), BELGRADE)).toBe('2026-09-13')
  })

  it('is one evening on the nights the clocks change', () => {
    expect(eveningOf('2026-03-29T02:59:00Z')).toBe('2026-03-28')
    expect(eveningOf('2026-10-25T00:30:00Z')).toBe('2026-10-24')
    expect(eveningOf('2026-10-25T01:30:00Z')).toBe('2026-10-24')
    expect(eveningOf('2026-10-25T04:00:00Z')).toBe('2026-10-25')
  })
})
