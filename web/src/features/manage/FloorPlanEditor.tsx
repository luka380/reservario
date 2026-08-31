import { useState } from 'react'
import { useParams } from 'react-router-dom'
import { useTranslation } from 'react-i18next'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { restaurants } from '@/api/endpoints'
import { Button, ErrorNotice, Field, Panel, Spinner, inputStyle } from '@/components/ui'
import type { Table } from '@/api/gen/reservario/restaurant/v1/restaurant_service_pb.js'

/**
 * The room, as the manager arranges it.
 *
 * Dragging writes geometry back to the same fields the staff floor reads, so the two
 * screens cannot disagree about where a table is. Splitting a table is not a drawing
 * operation: it creates real units the booking system can occupy separately, which is why
 * it is a button and not a gesture.
 */
export default function FloorPlanEditor() {
  const { slug = '' } = useParams()
  const { t } = useTranslation()
  const queryClient = useQueryClient()
  const [selected, setSelected] = useState<Table | null>(null)
  const [drag, setDrag] = useState<{ id: string; dx: number; dy: number } | null>(null)

  const restaurant = useQuery({ queryKey: ['restaurant', slug], queryFn: () => restaurants.get(slug) })
  const restaurantId = restaurant.data?.id?.value

  const plan = useQuery({
    queryKey: ['floor-plan', restaurantId],
    enabled: Boolean(restaurantId),
    queryFn: () => restaurants.floorPlan(restaurantId!),
  })

  const invalidate = () => void queryClient.invalidateQueries({ queryKey: ['floor-plan', restaurantId] })

  const save = useMutation({
    mutationFn: (table: Table) =>
      restaurants.upsertTable(restaurantId!, {
        id: { value: table.id!.value },
        areaId: { value: table.areaId!.value },
        label: table.label,
        seatsMin: table.seatsMin,
        seatsMax: table.seatsMax,
        shape: table.shape,
        posX: table.posX,
        posY: table.posY,
        width: table.width,
        height: table.height,
        rotation: table.rotation,
        combinable: table.combinable,
        divisible: table.divisible,
      }),
    onSuccess: invalidate,
  })

  const split = useMutation({
    mutationFn: (table: Table) =>
      restaurants.splitTable(restaurantId!, table.id!.value, [
        { label: 'A', seats: Math.floor(table.seatsMax / 2) },
        { label: 'B', seats: table.seatsMax - Math.floor(table.seatsMax / 2) },
      ]),
    onSuccess: invalidate,
  })

  const unsplit = useMutation({
    mutationFn: (table: Table) => restaurants.unsplitTable(restaurantId!, table.id!.value),
    onSuccess: invalidate,
  })

  if (restaurant.isPending || plan.isPending) return <Spinner />
  if (restaurant.error) return <ErrorNotice error={restaurant.error} />
  if (plan.error) return <ErrorNotice error={plan.error} />

  const tables = plan.data!.tables.filter((table) => table.status === 'ACTIVE')
  const bounds = tables.reduce(
    (box, table) => ({ w: Math.max(box.w, table.posX + table.width + 60), h: Math.max(box.h, table.posY + table.height + 60) }),
    { w: 900, h: 600 },
  )

  return (
    <div style={{ display: 'grid', gridTemplateColumns: 'minmax(0, 1fr) 300px', gap: 'var(--sp-4)', padding: 'var(--sp-4)', alignItems: 'start' }}>
      <Panel title={t('floor.title')}>
        {(save.error != null || split.error != null || unsplit.error != null) && (
          <ErrorNotice error={save.error ?? split.error ?? unsplit.error} />
        )}
        <div
          style={{ position: 'relative', width: bounds.w, height: bounds.h, background: 'var(--c-surface)', borderRadius: 'var(--radius)' }}
          onPointerMove={(event) => {
            if (!drag) return
            const table = tables.find((candidate) => candidate.id?.value === drag.id)
            if (!table) return
            const rect = event.currentTarget.getBoundingClientRect()
            table.posX = Math.max(0, Math.round(event.clientX - rect.left - drag.dx))
            table.posY = Math.max(0, Math.round(event.clientY - rect.top - drag.dy))
            setSelected({ ...table })
          }}
          onPointerUp={() => {
            if (drag && selected) save.mutate(selected)
            setDrag(null)
          }}
        >
          {tables.map((table) => (
            <div
              key={table.id?.value}
              role="button"
              tabIndex={0}
              onPointerDown={(event) => {
                const rect = event.currentTarget.getBoundingClientRect()
                setSelected(table)
                setDrag({ id: table.id!.value, dx: event.clientX - rect.left, dy: event.clientY - rect.top })
              }}
              onKeyDown={(event) => {
                // Keyboard nudging, because a floor plan behind a trackpad is not the only
                // way this gets edited and dragging is not reachable without a pointer.
                const step = event.shiftKey ? 10 : 1
                const moves: Record<string, [number, number]> = {
                  ArrowLeft: [-step, 0], ArrowRight: [step, 0], ArrowUp: [0, -step], ArrowDown: [0, step],
                }
                const move = moves[event.key]
                if (!move) return
                event.preventDefault()
                table.posX = Math.max(0, table.posX + move[0])
                table.posY = Math.max(0, table.posY + move[1])
                setSelected({ ...table })
                save.mutate(table)
              }}
              style={{
                position: 'absolute',
                left: table.posX,
                top: table.posY,
                width: table.width,
                height: table.height,
                transform: `rotate(${table.rotation}deg)`,
                background: 'var(--c-bg)',
                border: selected?.id?.value === table.id?.value ? '3px solid var(--c-accent)' : '1px solid var(--c-border)',
                borderRadius: table.shape === 'ROUND' ? '50%' : 'var(--radius)',
                display: 'flex',
                flexDirection: 'column',
                alignItems: 'center',
                justifyContent: 'center',
                cursor: 'grab',
                touchAction: 'none',
              }}
            >
              <strong>{table.label}</strong>
              <span style={{ fontSize: 'var(--fs-sm)', color: 'var(--c-text-dim)' }}>
                {table.units.filter((u) => u.status === 'ACTIVE').length > 1
                  ? table.units.filter((u) => u.status === 'ACTIVE').map((u) => u.label).join('|')
                  : `${table.seatsMin}–${table.seatsMax}`}
              </span>
            </div>
          ))}
        </div>
      </Panel>

      <Panel title={selected?.label ?? t('app.none')}>
        {selected ? (
          <>
            <Field label={t('reservation.table')}>
              <input
                value={selected.label}
                onChange={(e) => setSelected({ ...selected, label: e.target.value } as Table)}
                style={inputStyle}
              />
            </Field>
            <div style={{ display: 'flex', gap: 'var(--sp-2)' }}>
              <Field label="min">
                <input
                  type="number"
                  value={selected.seatsMin}
                  onChange={(e) => setSelected({ ...selected, seatsMin: +e.target.value } as Table)}
                  style={inputStyle}
                />
              </Field>
              <Field label="max">
                <input
                  type="number"
                  value={selected.seatsMax}
                  onChange={(e) => setSelected({ ...selected, seatsMax: +e.target.value } as Table)}
                  style={inputStyle}
                />
              </Field>
            </div>
            <Button variant="primary" onClick={() => save.mutate(selected)} style={{ width: '100%', marginBottom: 'var(--sp-2)' }}>
              {t('app.save')}
            </Button>
            {selected.units.filter((u) => u.status === 'ACTIVE').length > 1 ? (
              <Button onClick={() => unsplit.mutate(selected)} style={{ width: '100%' }}>
                {t('floor.undivide')}
              </Button>
            ) : (
              <Button
                onClick={() => split.mutate(selected)}
                disabledReason={selected.divisible ? undefined : t('app.none')}
                style={{ width: '100%' }}
              >
                {t('floor.divide')}
              </Button>
            )}
          </>
        ) : (
          <p style={{ color: 'var(--c-text-dim)' }}>{t('app.none')}</p>
        )}
      </Panel>
    </div>
  )
}
