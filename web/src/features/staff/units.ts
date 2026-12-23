import { instantOf } from '@/lib/format'
import type { Table } from '@/api/gen/reservario/restaurant/v1/restaurant_service_pb.js'
import type { UnitOccupancy } from '@/api/gen/reservario/reservation/v1/reservation_service_pb.js'

export type UnitState = 'FREE' | 'HELD' | 'RESERVED_SOON' | 'SEATED' | 'NEEDS_BILL' | 'BLOCKED'

const SOON_MINUTES = 45

/** What one unit is doing right now, going by the day's bookings alone. */
export function occupancyState(unit: UnitOccupancy, now: number): { state: UnitState; until?: Date; reservationId?: string } {
  for (const busy of unit.busy) {
    const from = instantOf(busy.from)?.getTime() ?? 0
    const to = instantOf(busy.to)?.getTime() ?? 0
    const reservationId = busy.reservationId?.value

    if (now >= from && now < to) {
      if (busy.kind === 'BLOCK' || busy.kind === 'MAINTENANCE') return { state: 'BLOCKED' }
      return { state: 'SEATED', until: new Date(to), reservationId }
    }
    // A table whose party arrives within the hour is not free to give away.
    if (from > now && from - now < SOON_MINUTES * 60_000) {
      return { state: 'RESERVED_SOON', until: new Date(from), reservationId }
    }
  }
  return { state: 'FREE' }
}

/** What the room calls a unit: `S4` when the table is whole, `S4A` when it is split. */
export function labelOf(tables: Table[], unitId: string): string {
  for (const table of tables) {
    for (const unit of table.units) {
      if (unit.id?.value === unitId) {
        return unit.label && unit.label !== 'whole' ? `${table.label}${unit.label}` : table.label
      }
    }
  }
  return '?'
}
