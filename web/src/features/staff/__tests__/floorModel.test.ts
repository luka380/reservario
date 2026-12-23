import { describe, expect, it } from 'vitest'
import { decode } from '@/api/decode'
import { FloorPlanSchema } from '@/api/gen/reservario/restaurant/v1/restaurant_service_pb.js'
import { DayGridSchema, ReservationSchema } from '@/api/gen/reservario/reservation/v1/reservation_service_pb.js'
import { TableSessionSchema } from '@/api/gen/reservario/ordering/v1/order_service_pb.js'
import { floorUnits, isFree } from '../floorModel'

const NOW = Date.parse('2026-09-12T17:00:00Z')
const minutes = (n: number) => new Date(NOW + n * 60_000).toISOString()

const table = (label: string, units = [{ id: { value: label }, label: 'whole', seats: 4, status: 'ACTIVE' }], status = 'ACTIVE') => ({
  id: { value: `table-${label}` },
  label,
  seatsMax: 4,
  status,
  units,
})
const plan = (...tables: object[]) => decode(FloorPlanSchema, { tables })
const reservation = (status: string, from: number, to: number) =>
  decode(ReservationSchema, { id: { value: 'b1' }, status, seatingAt: minutes(from), endsAt: minutes(to), tableUnitIds: [{ value: 'S1' }] })
const session = (billRequested: boolean) => decode(TableSessionSchema, { id: { value: 's1' }, billRequested, tableUnitIds: [{ value: 'S1' }] })
const grid = (...busy: object[]) => decode(DayGridSchema, { units: [{ tableUnitId: { value: 'S1' }, busy }] })

const stateOf = (more: Partial<Parameters<typeof floorUnits>[0]>) =>
  floorUnits({ plan: plan(table('S1')), reservations: [], sessions: [], ...more }, NOW)[0]?.state

describe('what a table is doing', () => {
  it('nothing', () => {
    expect(stateOf({})).toBe('FREE')
    expect(stateOf({ reservations: [reservation('CONFIRMED', 90, 180)] })).toBe('FREE')
  })

  it('waiting for a party that is near, or late', () => {
    expect(stateOf({ reservations: [reservation('CONFIRMED', 30, 120)] })).toBe('RESERVED_SOON')
    expect(stateOf({ reservations: [reservation('CONFIRMED', -20, 70)] })).toBe('RESERVED_SOON')
  })

  it('being booked by somebody at this moment', () => {
    expect(stateOf({ grid: grid({ kind: 'HOLD', from: minutes(30), to: minutes(120) }) })).toBe('HELD')
  })

  it('having people at it, who may want their bill', () => {
    const seated = [reservation('SEATED', -30, 60)]

    expect(stateOf({ reservations: seated })).toBe('SEATED')
    expect(stateOf({ reservations: seated, sessions: [session(false)] })).toBe('SEATED')
    expect(stateOf({ reservations: seated, sessions: [session(true)] })).toBe('NEEDS_BILL')
  })

  it('owing for people who have left', () => {
    expect(stateOf({ sessions: [session(false)] })).toBe('NEEDS_BILL')
  })

  it('out of use', () => {
    expect(stateOf({ grid: grid({ kind: 'BLOCK', from: minutes(-10), to: minutes(50) }) })).toBe('BLOCKED')
    expect(stateOf({ plan: plan(table('S1', undefined, 'OUT_OF_SERVICE')) })).toBe('BLOCKED')
  })
})

describe('the tables on the floor', () => {
  it('are the parts of a divided one, and never a retired one', () => {
    const half = (id: string, label: string) => ({ id: { value: id }, label, seats: 2, status: 'ACTIVE' })
    const units = floorUnits(
      { plan: plan(table('S5', [half('a', 'A'), half('b', 'B')]), table('S6', undefined, 'RETIRED')), reservations: [], sessions: [] },
      NOW,
    )

    expect(units.map((unit) => unit.label)).toEqual(['S5/A', 'S5/B'])
  })

  it('are free for a move when only the party moving is on them', () => {
    const busy = grid({ kind: 'RESERVATION', from: minutes(0), to: minutes(60), reservationId: { value: 'b1' } })

    expect(isFree(busy, 'S1', NOW, NOW + 60_000)).toBe(false)
    expect(isFree(busy, 'S1', NOW, NOW + 60_000, 'b1')).toBe(true)
    expect(isFree(busy, 'S1', NOW + 60 * 60_000, NOW + 90 * 60_000)).toBe(true)
  })
})
