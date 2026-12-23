import { useTranslation } from 'react-i18next'
import { Badge, type Tone } from './ui'

const TONES: Record<string, Tone> = { CONFIRMED: 'info', SEATED: 'busy', COMPLETED: 'ok', NO_SHOW: 'warn' }

export function ReservationBadge({ status }: { status: string }) {
  const { t } = useTranslation()
  return <Badge tone={TONES[status]}>{t(`reservation.status.${status}`)}</Badge>
}
