import { describe, expect, it } from 'vitest'
import { addDays, clockIn, instantAt, todayIn, weekdayOf } from '../dates'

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
