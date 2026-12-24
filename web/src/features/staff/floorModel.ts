import type { FloorPlan, Table } from '@/api/gen/reservario/restaurant/v1/restaurant_service_pb.js'
import type { DayGrid, OccupiedRange, Reservation } from '@/api/gen/reservario/reservation/v1/reservation_service_pb.js'
import type { TableSession } from '@/api/gen/reservario/ordering/v1/order_service_pb.js'
import { msOf } from '@/lib/dates'

export const UNIT_STATES = ['FREE', 'HELD', 'RESERVED_SOON', 'SEATED', 'NEEDS_BILL', 'BLOCKED'] as const
export type UnitState = (typeof UNIT_STATES)[number]

/** A party arriving within this long means the table is not free to give away. */
const SOON = 45 * 60_000

/** A bookable part of a table, and what is going on at it at this moment. */
export interface FloorUnit {
  id: string
  /** What the room calls it: `S4`, or `S4/A` when the table is divided. */
  label: string
  table: Table
  seats: number
  state: UnitState
  /** When the state is due to end, or for a table reserved soon, when they come. */
  until?: number
  /** The party at the table now. */
  seated?: Reservation
  /** The next one to come today. */
  next?: Reservation
  /** More than one only when somebody left without their bill being closed. */
  sessions: TableSession[]
  /** What keeps the table out of use, when that is something that can be lifted. */
  block?: OccupiedRange
}

export function unitLabel(table: Pick<Table, 'label' | 'units'>, unitId: string): string {
  const unit = table.units.find((candidate) => candidate.id?.value === unitId)
  return !unit || unit.label === 'whole' ? table.label : `${table.label}/${unit.label}`
}

export function floorUnits(
  { plan, grid, reservations, sessions }: { plan: FloorPlan; grid?: DayGrid; reservations: Reservation[]; sessions: TableSession[] },
  now: number,
): FloorUnit[] {
  const busyAt = new Map(grid?.units.map((unit) => [unit.tableUnitId?.value, unit.busy]))
  const holds = (unitId: string) => (item: { tableUnitIds: { value: string }[] }) =>
    item.tableUnitIds.some((unit) => unit.value === unitId)

  return plan.tables
    .filter((table) => table.status !== 'RETIRED')
    .flatMap((table) =>
      table.units
        .filter((unit) => unit.status === 'ACTIVE')
        .map((unit) => {
          const id = unit.id!.value
          const here = reservations.filter(holds(id))
          const seated = here.find((reservation) => reservation.status === 'SEATED')
          const next = here
            .filter((reservation) => reservation.status === 'CONFIRMED' && msOf(reservation.endsAt) > now)
            .sort((a, b) => msOf(a.seatingAt) - msOf(b.seatingAt))[0]
          const open = sessions.filter(holds(id))
          const busy = busyAt.get(id) ?? []
          return {
            id,
            label: unitLabel(table, id),
            table,
            seats: unit.seats,
            seated,
            next,
            sessions: open,
            block: busy.find((range) => range.occupancyId && range.kind === 'BLOCK' && covers(range, now)),
            ...stateOf({ table, busy, seated, next, open }, now),
          }
        }),
    )
}

const covers = (range: OccupiedRange, now: number) => msOf(range.from) <= now && now < msOf(range.to)

function stateOf(
  { table, busy, seated, next, open }: { table: Table; busy: OccupiedRange[]; seated?: Reservation; next?: Reservation; open: TableSession[] },
  now: number,
): { state: UnitState; until?: number } {
  if (open.some((session) => session.billRequested)) return { state: 'NEEDS_BILL' }
  if (seated) return { state: 'SEATED', until: msOf(seated.heldUntil ?? seated.endsAt) }
  // The party has gone, but what they owe is still on the table.
  if (open.length > 0) return { state: 'NEEDS_BILL' }

  const current = busy.filter((range) => covers(range, now))
  const blocked = current.find((range) => ['BLOCK', 'MAINTENANCE', 'CLOSED'].includes(range.kind))
  if (table.status !== 'ACTIVE' || blocked) return { state: 'BLOCKED', until: blocked && msOf(blocked.to) }
  // Late guests keep their table until somebody says they are not coming.
  if (next && msOf(next.seatingAt) - now < SOON) return { state: 'RESERVED_SOON', until: msOf(next.seatingAt) }

  const held = busy.find((range) => range.kind === 'HOLD' && msOf(range.from) - now < SOON && msOf(range.to) > now)
  return held ? { state: 'HELD', until: msOf(held.from) } : { state: 'FREE', until: next && msOf(next.seatingAt) }
}

/** Whether nothing is on the unit from [from] to [to], other than what belongs to [exceptFor]. */
export function isFree(grid: DayGrid | undefined, unitId: string, from: number, to: number, exceptFor?: string): boolean {
  const busy = grid?.units.find((unit) => unit.tableUnitId?.value === unitId)?.busy ?? []
  return !busy.some((range) => range.reservationId?.value !== exceptFor && msOf(range.from) < to && from < msOf(range.to))
}

/** The limit guests have online is not one for somebody taking a booking by telephone. */
export const BIGGEST_PARTY = 200
