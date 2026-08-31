import { useParams } from 'react-router-dom'
import { useTranslation } from 'react-i18next'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { booking, restaurants } from '@/api/endpoints'
import { formatDateTime, instantOf, people } from '@/lib/format'
import { Button, ErrorNotice, Panel, Spinner } from '@/components/ui'

/**
 * A guest's own booking, reached by the code in their confirmation.
 *
 * Deliberately usable without signing in: the code is what the guest has, and asking
 * someone to make an account before they can check a table they already booked is how a
 * restaurant loses a table to a no-show.
 */
export default function BookingStatus() {
  const { code = '' } = useParams()
  const { t } = useTranslation()
  const queryClient = useQueryClient()

  const reservation = useQuery({
    queryKey: ['reservation', code],
    queryFn: () => booking.get(code),
  })

  const restaurantId = reservation.data?.restaurantId?.value
  const restaurant = useQuery({
    queryKey: ['restaurant', restaurantId],
    enabled: Boolean(restaurantId),
    queryFn: () => restaurants.get(restaurantId!),
  })

  const cancel = useMutation({
    mutationFn: () => booking.cancel(reservation.data!.id!.value),
    onSuccess: () => queryClient.invalidateQueries({ queryKey: ['reservation', code] }),
  })

  if (reservation.isPending) return <Spinner />
  if (reservation.error) return <ErrorNotice error={reservation.error} />
  const found = reservation.data!
  const timezone = restaurant.data?.timezone ?? 'Europe/Belgrade'
  const cancellable = found.status === 'CONFIRMED'

  return (
    <div style={{ maxWidth: 520, margin: '0 auto', padding: 'var(--sp-5)' }}>
      <Panel title={restaurant.data?.name ?? t('app.loading')}>
        <dl style={{ display: 'grid', gridTemplateColumns: 'auto 1fr', gap: 'var(--sp-2) var(--sp-4)', margin: 0 }}>
          <dt style={{ color: 'var(--c-text-dim)' }}>{t('booking.code')}</dt>
          <dd style={{ margin: 0 }}><strong>{found.code}</strong></dd>

          <dt style={{ color: 'var(--c-text-dim)' }}>{t('booking.step.time')}</dt>
          <dd style={{ margin: 0 }}>{formatDateTime(instantOf(found.seatingAt), timezone)}</dd>

          <dt style={{ color: 'var(--c-text-dim)' }}>{t('reservation.guests')}</dt>
          <dd style={{ margin: 0 }}>{people(found.partySize)}</dd>

          <dt style={{ color: 'var(--c-text-dim)' }}>{t('reservation.table')}</dt>
          <dd style={{ margin: 0 }}>{found.tableLabels.join(' + ') || '—'}</dd>

          <dt style={{ color: 'var(--c-text-dim)' }}>{t('booking.step.done')}</dt>
          <dd style={{ margin: 0 }}>{t(`reservation.status.${found.status}`, { defaultValue: found.status })}</dd>
        </dl>

        {cancel.error != null && <ErrorNotice error={cancel.error} />}

        {cancellable && (
          <Button
            variant="danger"
            style={{ marginTop: 'var(--sp-4)' }}
            disabled={cancel.isPending}
            onClick={() => {
              if (confirm(t('reservation.confirmCancel'))) cancel.mutate()
            }}
          >
            {t('reservation.cancel')}
          </Button>
        )}
        {found.status === 'CANCELLED' && <p style={{ color: 'var(--c-text-dim)' }}>{t('reservation.cancelled')}</p>}
      </Panel>
    </div>
  )
}
