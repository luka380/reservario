import { useTranslation } from 'react-i18next'
import { Button, Empty } from '@/components/ui'
import type { FloorPlan } from '@/api/gen/reservario/restaurant/v1/restaurant_service_pb.js'
import { unitLabel } from './floorModel'

/** Choosing one table or several, by room. Taken ones are shown too, so nobody wonders where they went. */
export function TablePicker({
  plan,
  isFree,
  value,
  onChange,
}: {
  plan: FloorPlan
  isFree: (unitId: string) => boolean
  value: string[]
  onChange: (unitIds: string[]) => void
}) {
  const { t } = useTranslation()
  const tables = plan.tables.filter((table) => table.status === 'ACTIVE')
  const rooms = [...plan.areas.map((area) => ({ id: area.id?.value, name: area.name })), { id: undefined, name: t('floor.noArea') }]
    .map((room) => ({ ...room, tables: tables.filter((table) => table.areaId?.value === room.id) }))
    .filter((room) => room.tables.length > 0)
  const seats = tables
    .flatMap((table) => table.units)
    .filter((unit) => value.includes(unit.id!.value))
    .reduce((sum, unit) => sum + unit.seats, 0)

  if (rooms.length === 0) return <Empty title={t('floor.noTables')} />
  return (
    <div className="stack">
      {rooms.map((room) => (
        <fieldset key={room.id ?? 'none'}>
          <legend>{room.name}</legend>
          <div className="slots">
            {room.tables.flatMap((table) =>
              table.units
                .filter((unit) => unit.status === 'ACTIVE')
                .map((unit) => {
                  const id = unit.id!.value
                  const chosen = value.includes(id)
                  return (
                    <Button
                      key={id}
                      aria-pressed={chosen}
                      disabledReason={!chosen && !isFree(id) && t('floor.state.SEATED')}
                      onClick={() => onChange(chosen ? value.filter((other) => other !== id) : [...value, id])}
                    >
                      {unitLabel(table, id)}
                      <span className="small">{t('floor.seatsShort', { count: unit.seats })}</span>
                    </Button>
                  )
                }),
            )}
          </div>
        </fieldset>
      ))}
      <p className="dim flush">{t('floor.chosenSeats', { count: seats })}</p>
    </div>
  )
}
