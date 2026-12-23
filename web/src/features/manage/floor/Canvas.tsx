import { useRef, useState } from 'react'
import { useTranslation } from 'react-i18next'
import { useQueryClient } from '@tanstack/react-query'
import { floorPlans } from '@/api/restaurants'
import { ErrorNotice } from '@/components/ui'
import { useAction, useHere } from '@/routes/here'
import type { FloorPlan, Table } from '@/api/gen/reservario/restaurant/v1/restaurant_service_pb.js'
import { GRID, requestOf, snapped, type Box } from './tableForm'

const MARGIN = 80
/** Less than this and it was a click, not a drag. */
const SLIP = 4

interface Drag {
  table: Table
  resizing: boolean
  startX: number
  startY: number
  box: Box
  moved: boolean
}

/** The room, seen from above. Tables are dragged, or moved with the arrow keys. */
export function Canvas({ tables, onOpen }: { tables: Table[]; onOpen: (table: Table) => void }) {
  const { t } = useTranslation()
  const { id } = useHere()
  const queryClient = useQueryClient()
  const [drag, setDrag] = useState<Drag | null>(null)
  const dragged = useRef(false)

  const show = (table: Table) =>
    queryClient.setQueryData<FloorPlan>(['floor-plan', id], (plan) =>
      plan && { ...plan, tables: plan.tables.map((other) => (other.id?.value === table.id?.value ? table : other)) },
    )
  const place = useAction(({ table, box }: { table: Table; box: Box }) => floorPlans.saveTable(id, requestOf(table, box)), {
    stale: ['timeline'],
    onDone: show,
  })
  const settle = (table: Table, box: Box) => {
    const next = snapped(box)
    show({ ...table, ...next })
    place.mutate({ table, box: next }, { onError: () => show(table) })
  }

  const grab = (event: React.PointerEvent, table: Table, resizing: boolean) => {
    if (event.button !== 0) return
    event.stopPropagation()
    event.currentTarget.setPointerCapture(event.pointerId)
    dragged.current = false
    const { posX, posY, width, height } = table
    setDrag({ table, resizing, startX: event.clientX, startY: event.clientY, box: { posX, posY, width, height }, moved: false })
  }
  const move = (event: React.PointerEvent) => {
    if (!drag) return
    const dx = event.clientX - drag.startX
    const dy = event.clientY - drag.startY
    if (!drag.moved && Math.hypot(dx, dy) < SLIP) return
    dragged.current = true
    const { posX, posY, width, height } = drag.table
    const box = drag.resizing ? { posX, posY, width: width + dx, height: height + dy } : { posX: posX + dx, posY: posY + dy, width, height }
    setDrag({ ...drag, moved: true, box: snapped(box) })
  }
  const drop = () => {
    if (drag?.moved) settle(drag.table, drag.box)
    setDrag(null)
  }
  const nudge = (event: React.KeyboardEvent, table: Table) => {
    const step = { ArrowLeft: [-GRID, 0], ArrowRight: [GRID, 0], ArrowUp: [0, -GRID], ArrowDown: [0, GRID] }[event.key]
    if (!step) return
    event.preventDefault()
    const [dx = 0, dy = 0] = step
    const { posX, posY, width, height } = table
    settle(table, event.shiftKey ? { posX, posY, width: width + dx, height: height + dy } : { posX: posX + dx, posY: posY + dy, width, height })
  }

  const boxOf = (table: Table): Box => (drag?.table.id?.value === table.id?.value ? drag!.box : table)
  const right = Math.max(600, ...tables.map((table) => boxOf(table).posX + boxOf(table).width)) + MARGIN
  const bottom = Math.max(300, ...tables.map((table) => boxOf(table).posY + boxOf(table).height)) + MARGIN

  return (
    <>
      <ErrorNotice error={place.error} />
      <div className="floor">
        <div className="floor__plan" style={{ width: right, height: bottom }}>
          {tables.map((table) => {
            const box = boxOf(table)
            return (
              <button
                key={table.id!.value}
                type="button"
                className={`editor__table${table.status === 'ACTIVE' ? '' : ' editor__table--off'}${table.shape === 'ROUND' ? ' unit--round' : ''}`}
                style={{ left: box.posX, top: box.posY, width: box.width, height: box.height, transform: `rotate(${table.rotation}deg)` }}
                aria-label={t('plan.tableLabel', { label: table.label, min: table.seatsMin, max: table.seatsMax })}
                onPointerDown={(event) => grab(event, table, false)}
                onPointerMove={move}
                onPointerUp={drop}
                onPointerCancel={() => setDrag(null)}
                onKeyDown={(event) => nudge(event, table)}
                onClick={() => {
                  if (!dragged.current) onOpen(table)
                  dragged.current = false
                }}
              >
                <strong>{table.label}</strong>
                <small>
                  {table.seatsMin}–{table.seatsMax}
                </small>
                <span className="editor__handle" onPointerDown={(event) => grab(event, table, true)} />
              </button>
            )
          })}
        </div>
      </div>
    </>
  )
}
