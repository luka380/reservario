import { useTranslation } from 'react-i18next'
import { useHere } from '@/routes/here'
import type { Reservation } from '@/api/gen/reservario/reservation/v1/reservation_service_pb.js'
import { useOpenSessions } from './useFloor'

/** Says why a party that is sitting down has no bill to open, to whoever would be looking for one. */
export function NoBill({ party }: { party: Reservation }) {
  const { t } = useTranslation()
  const { live, can } = useHere()
  const { data } = useOpenSessions()
  if (party.status !== 'SEATED' || !can('order:create') || !data) return null
  if (data.sessions.some((session) => session.reservationId?.value === party.id?.value)) return null
  return (
    <p className="notice notice--warn flush" role="status">
      {t(live === 'delayed' ? 'floor.noBillDelayed' : 'floor.noBill')}
    </p>
  )
}
