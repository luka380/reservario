import { useState } from 'react'
import { useParams } from 'react-router-dom'
import { useTranslation } from 'react-i18next'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { booking, restaurants } from '@/api/endpoints'
import { useCan } from '@/auth/permissions'
import { useEventStream } from '@/lib/useEventStream'
import { formatTime, instantOf, isoToday, people } from '@/lib/format'
import { Button, ErrorNotice, Panel, Spinner, inputStyle } from '@/components/ui'

const STATUSES = ['', 'CONFIRMED', 'SEATED', 'COMPLETED', 'CANCELLED', 'NO_SHOW'] as const

export default function DayReservations() {
  const { slug = '' } = useParams()
  const { t } = useTranslation()
  const queryClient = useQueryClient()
  const [date, setDate] = useState(isoToday())
  const [status, setStatus] = useState<string>('')

  const restaurant = useQuery({ queryKey: ['restaurant', slug], queryFn: () => restaurants.get(slug) })
  const restaurantId = restaurant.data?.id?.value
  const timezone = restaurant.data?.timezone ?? 'Europe/Belgrade'
  const canSeat = useCan('reservation:seat', restaurantId)
  const canCancel = useCan('reservation:cancel', restaurantId)
  useEventStream(restaurantId)

  const list = useQuery({
    queryKey: ['reservations', restaurantId, date, status],
    enabled: Boolean(restaurantId),
    queryFn: () => booking.list(restaurantId!, { date, status: status || undefined }),
  })

  const act = useMutation({
    mutationFn: ({ id, action }: { id: string; action: 'seat' | 'complete' | 'noShow' | 'cancel' }) =>
      action === 'seat'
        ? booking.seat(id)
        : action === 'complete'
          ? booking.complete(id)
          : action === 'noShow'
            ? booking.noShow(id)
            : booking.cancel(id),
    onSuccess: () => void queryClient.invalidateQueries({ queryKey: ['reservations', restaurantId] }),
  })

  if (restaurant.isPending) return <Spinner />
  if (restaurant.error) return <ErrorNotice error={restaurant.error} />

  return (
    <div style={{ maxWidth: 960, margin: '0 auto', padding: 'var(--sp-4)', display: 'grid', gap: 'var(--sp-3)' }}>
      <div style={{ display: 'flex', gap: 'var(--sp-3)', alignItems: 'center', flexWrap: 'wrap' }}>
        <input type="date" value={date} onChange={(e) => setDate(e.target.value)} style={{ ...inputStyle, width: 180 }} />
        <select value={status} onChange={(e) => setStatus(e.target.value)} style={{ ...inputStyle, width: 200 }}>
          {STATUSES.map((s) => (
            <option key={s} value={s}>
              {s ? t(`reservation.status.${s}`) : t('app.none')}
            </option>
          ))}
        </select>
      </div>

      {act.error != null && <ErrorNotice error={act.error} />}
      {list.isPending && <Spinner />}
      {list.error != null && <ErrorNotice error={list.error} />}

      {list.data?.reservations.map((reservation) => (
        <Panel key={reservation.id?.value}>
          <div style={{ display: 'flex', gap: 'var(--sp-3)', alignItems: 'center', flexWrap: 'wrap' }}>
            <strong style={{ minWidth: 60 }}>{formatTime(instantOf(reservation.seatingAt), timezone)}</strong>
            <span style={{ minWidth: 180 }}>
              {reservation.contactName}
              <span style={{ color: 'var(--c-text-dim)' }}> · {people(reservation.partySize)}</span>
            </span>
            <span style={{ color: 'var(--c-text-dim)' }}>{reservation.tableLabels.join(' + ') || '—'}</span>
            <span style={{ color: 'var(--c-text-dim)' }}>{t(`reservation.status.${reservation.status}`, { defaultValue: reservation.status })}</span>
            {reservation.guestNote && <em style={{ color: 'var(--c-text-dim)' }}>{reservation.guestNote}</em>}

            <span style={{ marginLeft: 'auto', display: 'flex', gap: 'var(--sp-2)' }}>
              {reservation.status === 'CONFIRMED' && (
                <>
                  <Button
                    disabledReason={canSeat ? undefined : t('errors.PERMISSION_DENIED')}
                    onClick={() => act.mutate({ id: reservation.id!.value, action: 'seat' })}
                  >
                    {t('floor.seat')}
                  </Button>
                  <Button
                    disabledReason={canSeat ? undefined : t('errors.PERMISSION_DENIED')}
                    onClick={() => act.mutate({ id: reservation.id!.value, action: 'noShow' })}
                  >
                    {t('reservation.status.NO_SHOW')}
                  </Button>
                  <Button
                    variant="danger"
                    disabledReason={canCancel ? undefined : t('errors.PERMISSION_DENIED')}
                    onClick={() => act.mutate({ id: reservation.id!.value, action: 'cancel' })}
                  >
                    {t('reservation.cancel')}
                  </Button>
                </>
              )}
              {reservation.status === 'SEATED' && (
                <Button onClick={() => act.mutate({ id: reservation.id!.value, action: 'complete' })}>
                  {t('reservation.status.COMPLETED')}
                </Button>
              )}
            </span>
          </div>
        </Panel>
      ))}

      {list.data?.reservations.length === 0 && <p style={{ color: 'var(--c-text-dim)' }}>{t('app.none')}</p>}
    </div>
  )
}
