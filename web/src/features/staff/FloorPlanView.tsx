import { useRef } from 'react'
import { useTranslation } from 'react-i18next'
import { useHere } from '@/routes/here'
import { formatTime } from '@/lib/format'
import { useWidth } from '@/lib/useWidth'
import type { FloorPlan } from '@/api/gen/reservario/restaurant/v1/restaurant_service_pb.js'
import { UNIT_STATES, type FloorUnit } from './floorModel'

const MARGIN = 40
const SMALLEST_ZOOM = 0.65
const ROUNDED: Record<string, string> = { ROUND: ' unit--round', BAR: ' unit--bar' }

interface FloorProps {
  units: FloorUnit[]
  selected: string[]
  onToggle: (unitId: string) => void
}

/** The room as the manager drew it, because people know their tables by where they stand. */
export function FloorPlanView({ units, selected, onToggle }: FloorProps) {
  const tables = [...new Map(units.map((unit) => [unit.table.id!.value, unit.table])).values()]
  const left = Math.min(...tables.map((table) => table.posX)) - MARGIN / 2
  const top = Math.min(...tables.map((table) => table.posY)) - MARGIN / 2
  const width = Math.max(...tables.map((table) => table.posX + table.width)) - left + MARGIN / 2
  const height = Math.max(...tables.map((table) => table.posY + table.height)) - top + MARGIN / 2

  const room = useRef<HTMLDivElement>(null)
  const available = useWidth(room)
  // The whole room on one screen when that leaves it legible, and scrolling when it does not.
  const zoom = Math.max(SMALLEST_ZOOM, Math.min(1, available / width))

  return (
    <div ref={room} className="floor">
      <div className="floor__plan" style={{ width, height, zoom }}>
        {tables.map((table) => (
          <div
            key={table.id!.value}
            className="floor__table"
            style={{
              left: table.posX - left,
              top: table.posY - top,
              width: table.width,
              height: table.height,
              transform: table.rotation ? `rotate(${table.rotation}deg)` : undefined,
            }}
          >
            {units
              .filter((unit) => unit.table.id!.value === table.id!.value)
              .map((unit) => (
                <Unit key={unit.id} unit={unit} selected={selected.includes(unit.id)} onToggle={onToggle} shape={ROUNDED[table.shape]} />
              ))}
          </div>
        ))}
      </div>
    </div>
  )
}

/** The same tables in rows, for a screen too narrow for the plan. */
export function FloorList({ units, plan, selected, onToggle }: FloorProps & { plan: FloorPlan }) {
  const { t } = useTranslation()
  const rooms = [...plan.areas.map((area) => ({ id: area.id?.value, name: area.name })), { id: undefined, name: t('floor.noArea') }]
  return (
    <div className="stack">
      {rooms.map((room) => {
        const here = units.filter((unit) => unit.table.areaId?.value === room.id)
        if (here.length === 0) return null
        return (
          <section key={room.id ?? 'none'} className="stack stack--tight">
            <h2 className="flush small dim">{room.name}</h2>
            <div className="unit-list">
              {here.map((unit) => (
                <Unit key={unit.id} unit={unit} selected={selected.includes(unit.id)} onToggle={onToggle} />
              ))}
            </div>
          </section>
        )
      })}
    </div>
  )
}

function Unit({ unit, selected, onToggle, shape = '' }: { unit: FloorUnit; selected: boolean; onToggle: (unitId: string) => void; shape?: string }) {
  const { t } = useTranslation()
  const { timezone } = useHere()
  const state = t(`floor.state.${unit.state}`)
  const party = unit.seated?.contactName ?? (unit.state === 'RESERVED_SOON' ? unit.next?.contactName : undefined)
  return (
    <button
      type="button"
      className={`unit unit--${unit.state}${shape}`}
      aria-pressed={selected}
      aria-label={[unit.label, state, party].filter(Boolean).join(', ')}
      title={[state, party].filter(Boolean).join(' · ')}
      onClick={() => onToggle(unit.id)}
    >
      <strong>{unit.label}</strong>
      <small>{party || t('floor.seatsShort', { count: unit.seats })}</small>
      {unit.until !== undefined && <small className="num">{formatTime(unit.until, timezone)}</small>}
    </button>
  )
}

export function Legend() {
  const { t } = useTranslation()
  return (
    <ul className="legend">
      {UNIT_STATES.map((state) => (
        <li key={state}>
          <span className={`unit unit--${state}`} />
          {t(`floor.state.${state}`)}
        </li>
      ))}
    </ul>
  )
}
