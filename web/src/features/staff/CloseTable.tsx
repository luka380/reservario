import { useNavigate } from 'react-router-dom'
import { useTranslation } from 'react-i18next'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { booking, pos } from '@/api/endpoints'
import { useCan } from '@/auth/permissions'
import { Button, ErrorNotice } from '@/components/ui'
import { outstandingOf } from './bills'
import type { TableSession } from '@/api/gen/reservario/ordering/v1/order_service_pb.js'

/**
 * The end of the visit: the table goes back to the floor.
 *
 * Deliberately a separate press from taking the last payment. People pay and stay for
 * another coffee, and a table that turned green the moment the card went through would be
 * given away from under them.
 */
export function CloseTable({
  slug,
  restaurantId,
  session,
}: {
  slug: string
  restaurantId: string
  session: TableSession
}) {
  const { t } = useTranslation()
  const navigate = useNavigate()
  const queryClient = useQueryClient()
  const sessionId = session.id!.value
  const canClose = useCan('payment:take', restaurantId)

  const bills = useQuery({
    queryKey: ['bills', restaurantId, sessionId],
    queryFn: () => pos.bills(restaurantId, sessionId),
  })
  const unpaid = bills.data?.bills.some((bill) => outstandingOf(bill) > 0) ?? true

  const close = useMutation({
    mutationFn: async () => {
      // Two services, so two steps, and either can be the one that failed last time. Each
      // is skipped when it is already done, which is what makes pressing again safe.
      if (session.status === 'OPEN') await pos.close(restaurantId, sessionId)

      const reservationId = session.reservationId?.value
      if (!reservationId) return
      const reservation = await booking.get(reservationId)
      if (reservation.status === 'SEATED') await booking.complete(reservationId)
    },
    onSuccess: () => void navigate(`/sala/${slug}`),
    onSettled: () => {
      for (const key of ['session', 'sessions', 'bills', 'reservations', 'day-grid']) {
        void queryClient.invalidateQueries({ queryKey: [key, restaurantId] })
      }
    },
  })

  return (
    <div>
      <Button
        disabled={close.isPending || bills.isPending}
        disabledReason={
          !canClose ? t('errors.PERMISSION_DENIED') : unpaid && bills.data ? t('pos.closeNeedsPayment') : undefined
        }
        onClick={() => close.mutate()}
        style={{ width: '100%' }}
      >
        {t('pos.closeSession')}
      </Button>
      {close.error != null && <ErrorNotice error={close.error} />}
    </div>
  )
}
