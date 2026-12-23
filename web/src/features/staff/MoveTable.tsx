import { useState } from 'react'
import { useTranslation } from 'react-i18next'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { booking, pos, restaurants } from '@/api/endpoints'
import { useCan } from '@/auth/permissions'
import { isoToday } from '@/lib/format'
import { useNow } from '@/lib/useNow'
import { Button, ErrorNotice, Sheet, Spinner } from '@/components/ui'
import type { TableSession } from '@/api/gen/reservario/ordering/v1/order_service_pb.js'
import { labelOf, occupancyState } from './units'

/**
 * Moves a party, and their bill, to other tables.
 *
 * A booked party is two records — the reservation holding the table and the session holding
 * the bill — so it takes the permission to change both.
 */
export function MoveTable({ restaurantId, session }: { restaurantId: string; session: TableSession }) {
  const { t } = useTranslation()
  const [choosing, setChoosing] = useState(false)
  const canMoveBill = useCan('order:modify', restaurantId)
  const canReassign = useCan('reservation:assign', restaurantId)
  const allowed = canMoveBill && (canReassign || !session.reservationId?.value)

  return (
    <>
      <Button
        disabled={session.status !== 'OPEN'}
        disabledReason={allowed ? undefined : t('errors.PERMISSION_DENIED')}
        onClick={() => setChoosing(true)}
        style={{ width: '100%' }}
      >
        {t('pos.move')}
      </Button>
      {choosing && <MoveSheet restaurantId={restaurantId} session={session} onClose={() => setChoosing(false)} />}
    </>
  )
}

function MoveSheet({
  restaurantId,
  session,
  onClose,
}: {
  restaurantId: string
  session: TableSession
  onClose: () => void
}) {
  const { t } = useTranslation()
  const queryClient = useQueryClient()
  const now = useNow()
  const own = session.tableUnitIds.map((unit) => unit.value)
  const [chosen, setChosen] = useState(own)

  const plan = useQuery({ queryKey: ['floor-plan', restaurantId], queryFn: () => restaurants.floorPlan(restaurantId) })
  const sessions = useQuery({ queryKey: ['sessions', restaurantId], queryFn: () => pos.openSessions(restaurantId) })
  const grid = useQuery({
    queryKey: ['day-grid', restaurantId],
    queryFn: () => booking.dayGrid(restaurantId, isoToday()),
  })

  const move = useMutation({
    mutationFn: async () => {
      const labels = chosen.map((id) => labelOf(plan.data?.tables ?? [], id))
      // The reservation first: its exclusion constraint is what refuses a table somebody else
      // has just been given, and a refusal has to come before the bill has gone anywhere.
      const reservationId = session.reservationId?.value
      if (reservationId) await booking.assignTables(reservationId, chosen)
      await pos.move(restaurantId, session.id!.value, {
        tableUnitIds: chosen.map((value) => ({ value })),
        tableLabels: labels,
      })
    },
    onSuccess: onClose,
    onSettled: () => {
      for (const key of ['session', 'sessions', 'reservations', 'day-grid']) {
        void queryClient.invalidateQueries({ queryKey: [key, restaurantId] })
      }
    },
  })

  const failure = plan.error ?? sessions.error ?? grid.error ?? move.error
  const loading = plan.isPending || sessions.isPending || grid.isPending

  // An open bill counts as taken even with no booking behind it, exactly as on the floor.
  const taken = new Set([
    ...(sessions.data?.sessions ?? []).flatMap((other) => other.tableUnitIds.map((unit) => unit.value)),
    ...(grid.data?.units ?? [])
      .filter((unit) => occupancyState(unit, now).state !== 'FREE')
      .map((unit) => unit.tableUnitId!.value),
  ])
  const units = (plan.data?.tables ?? [])
    .filter((table) => table.status === 'ACTIVE')
    .flatMap((table) => table.units)
    .filter((unit) => unit.status === 'ACTIVE' && (own.includes(unit.id!.value) || !taken.has(unit.id!.value)))

  const unchanged = chosen.length === own.length && chosen.every((id) => own.includes(id))

  return (
    <Sheet label={t('pos.move')}>
      <h2 style={{ marginTop: 0 }}>
        {t('pos.move')}: {session.tableLabels.join(' + ')}
      </h2>
      <p style={{ color: 'var(--c-text-dim)' }}>{t('pos.moveHint')}</p>
      {loading && failure == null && <Spinner />}
      {!loading && units.length === own.length && <p>{t('pos.moveNoneFree')}</p>}
      {!loading && (
        <div style={{ display: 'flex', flexWrap: 'wrap', gap: 'var(--sp-2)', marginBottom: 'var(--sp-4)' }}>
          {units.map((unit) => {
            const id = unit.id!.value
            const active = chosen.includes(id)
            return (
              <Button
                key={id}
                variant={active ? 'primary' : 'ghost'}
                aria-pressed={active}
                onClick={() => setChosen(active ? chosen.filter((other) => other !== id) : [...chosen, id])}
              >
                <span>{labelOf(plan.data?.tables ?? [], id)}</span>
                <span style={{ fontSize: 'var(--fs-sm)' }}>{unit.seats}</span>
              </Button>
            )
          })}
        </div>
      )}
      {failure != null && <ErrorNotice error={failure} />}
      <div style={{ display: 'flex', gap: 'var(--sp-2)', justifyContent: 'flex-end' }}>
        <Button onClick={onClose}>{t('app.cancel')}</Button>
        <Button
          variant="primary"
          disabled={loading || move.isPending || chosen.length === 0 || unchanged}
          onClick={() => move.mutate()}
        >
          {t('app.confirm')}
        </Button>
      </div>
    </Sheet>
  )
}
