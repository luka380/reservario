import { useState } from 'react'
import { useTranslation } from 'react-i18next'
import { booking } from '@/api/booking'
import { floorPlans } from '@/api/restaurants'
import { Badge, Button, ErrorNotice, Panel } from '@/components/ui'
import { instantOf, msOf } from '@/lib/dates'
import { formatMoney, formatTime, people } from '@/lib/format'
import { useAction, useHere } from '@/routes/here'
import type { FloorUnit } from './floorModel'
import { NoBill } from './NoBill'
import { BlockSheet, SplitSheet, WalkInSheet } from './TableSheets'
import { FLOOR } from './stale'


/** What can be done with the tables that are picked on the floor. */
export function SelectedTables({
  units,
  now,
  onClear,
  onOpen,
  onSession,
}: {
  units: FloorUnit[]
  now: number
  onClear: () => void
  onOpen: (reservationId: string) => void
  onSession: (sessionId: string) => void
}) {
  const { t } = useTranslation()
  const { id, can, timezone } = useHere()
  const [asking, setAsking] = useState<'walk-in' | 'block' | 'split' | null>(null)
  const unblock = useAction(
    async (blocked: FloorUnit[]) => {
      for (const unit of blocked) if (unit.block) await booking.releaseBlock(id, unit.block.occupancyId!.value)
    },
    { stale: FLOOR },
  )
  const merge = useAction((tableId: string) => floorPlans.unsplit(id, tableId), { stale: FLOOR, onDone: onClear })
  const inService = useAction((tableId: string) => floorPlans.setTableStatus(id, tableId, 'ACTIVE'), { stale: FLOOR })

  if (units.length === 0) {
    return (
      <Panel title={t('floor.pickTable')}>
        <p className="dim flush">{t('floor.pickTableHint')}</p>
      </Panel>
    )
  }

  const only = units.length === 1 ? units[0] : undefined
  const nobodyThere = units.every((unit) => !unit.seated && unit.state !== 'BLOCKED')
  const blocked = units.filter((unit) => unit.block)
  const table = only?.table
  const divided = table ? table.units.filter((unit) => unit.status === 'ACTIVE').length > 1 : false
  const refused = t('errors.PERMISSION_DENIED')
  const mayManage = can('table:manage')

  return (
    <Panel
      title={units.map((unit) => unit.label).join(' + ')}
      actions={
        <Button small variant="quiet" onClick={onClear}>
          {t('floor.clear')}
        </Button>
      }
    >
      <div className="stack">
        {units.map((unit) => (
          <div key={unit.id} className="stack stack--tight">
            <div className="row">
              {!only && <strong>{unit.label}</strong>}
              <Badge>{t(`floor.state.${unit.state}`)}</Badge>
              <span className="dim">{t('floor.seats', { count: unit.seats })}</span>
            </div>
            {unit.block?.reason && <p className="dim flush">{unit.block.reason}</p>}
            {unit.seated && (
              <Button onClick={() => onOpen(unit.seated!.id!.value)}>
                {unit.seated.contactName || t('reservation.walkIn')} · {people(unit.seated.partySize)} · {t('floor.until', { time: formatTime(instantOf(unit.seated.heldUntil ?? unit.seated.endsAt), timezone) })}
              </Button>
            )}
            {unit.seated && <NoBill party={unit.seated} />}
            {unit.sessions.map((session) => (
              <Button key={session.id!.value} variant="primary" onClick={() => onSession(session.id!.value)}>
                {t(session.reservationId?.value === unit.seated?.id?.value ? 'floor.openBill' : 'floor.leftBill')} ·{' '}
                {t('till.ordered', { amount: formatMoney(session.runningTotal) })}
              </Button>
            ))}
            {unit.next && (
              <Button onClick={() => onOpen(unit.next!.id!.value)}>
                {t(msOf(unit.next.seatingAt) < now ? 'floor.expected' : 'floor.next', { time: formatTime(instantOf(unit.next.seatingAt), timezone) })} · {unit.next.contactName} ·{' '}
                {people(unit.next.partySize)}
              </Button>
            )}
          </div>
        ))}

        <ErrorNotice error={unblock.error ?? merge.error ?? inService.error} />
        <div className="row">
          {nobodyThere && (
            <Button variant="primary" disabledReason={!can('reservation:seat') && refused} onClick={() => setAsking('walk-in')}>
              {t('floor.walkIn')}
            </Button>
          )}
          {blocked.length > 0 && (
            <Button disabled={unblock.isPending} disabledReason={!mayManage && refused} onClick={() => unblock.mutate(blocked)}>
              {t('floor.unblock')}
            </Button>
          )}
          {nobodyThere && (
            <Button disabledReason={!mayManage && refused} onClick={() => setAsking('block')}>
              {t('floor.block')}
            </Button>
          )}
          {table?.status === 'OUT_OF_SERVICE' && (
            <Button disabled={inService.isPending} disabledReason={!mayManage && refused} onClick={() => inService.mutate(table.id!.value)}>
              {t('floor.unblock')}
            </Button>
          )}
          {table?.divisible && !divided && nobodyThere && (
            <Button disabledReason={!mayManage && refused} onClick={() => setAsking('split')}>
              {t('floor.divide')}
            </Button>
          )}
          {table && divided && (
            <Button disabled={merge.isPending} disabledReason={!mayManage && refused} onClick={() => merge.mutate(table.id!.value)}>
              {t('floor.unite')}
            </Button>
          )}
        </div>
      </div>

      {asking === 'walk-in' && (
        <WalkInSheet
          units={units}
          onClose={() => setAsking(null)}
          onSeated={(sessionId) => {
            // Without a bill to go to, the tables stay picked and say why.
            if (!sessionId) return
            onClear()
            onSession(sessionId)
          }}
        />
      )}
      {asking === 'block' && <BlockSheet units={units} now={now} onClose={() => setAsking(null)} />}
      {asking === 'split' && table && (
        <SplitSheet
          table={table}
          onClose={() => {
            setAsking(null)
            onClear()
          }}
        />
      )}
    </Panel>
  )
}
