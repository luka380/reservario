import { useTranslation } from 'react-i18next'
import { Link } from 'react-router-dom'
import { useQueries } from '@tanstack/react-query'
import { booking } from '@/api/booking'
import { schedules } from '@/api/schedules'
import { Button, ErrorNotice, Loaded, Panel } from '@/components/ui'
import { isoOf, type IsoDate } from '@/lib/dates'
import { formatDay } from '@/lib/format'
import { useAction, useHere } from '@/routes/here'
import { HORIZON, usePreview } from './Difference'

/** Turns the rules into days guests can book. */
export function Publish({ onPublished }: { onPublished: () => void }) {
  const { t } = useTranslation()
  const { id } = useHere()
  const preview = usePreview()
  const publish = useAction(() => schedules.publish(id, HORIZON), {
    stale: ['days', 'day-grid', 'schedule-preview', 'timeline'],
    onDone: onPublished,
  })
  return (
    <Panel title={t('hours.publishTitle')}>
      <Loaded query={preview}>
        {({ days, protectedCount }) => {
          const waiting = days.filter((day) => day.changes && !day.protectedByHumanEdit).length
          return (
            <div className="stack">
              <p className="flush">{waiting === 0 ? t('hours.upToDate') : t('hours.waiting', { count: waiting })}</p>
              {protectedCount > 0 && <p className="small dim flush">{t('hours.protected', { count: protectedCount })}</p>}
              <StillBooked dates={days.filter((day) => day.changes && !day.protectedByHumanEdit && day.status === 'CLOSED').map((day) => isoOf(day.date))} />
              <ErrorNotice error={publish.error} />
              <div>
                <Button variant="primary" disabled={publish.isPending || waiting === 0} onClick={() => publish.mutate()}>
                  {t('hours.publish')}
                </Button>
              </div>
            </div>
          )
        }}
      </Loaded>
    </Panel>
  )
}

const MOST_DAYS = 14

/** Rules do not cancel anybody, so whoever closes a day is shown who was already promised a table. */
function StillBooked({ dates }: { dates: IsoDate[] }) {
  const { t } = useTranslation()
  const { id, slug } = useHere()
  const booked = useQueries({
    queries: dates.slice(0, MOST_DAYS).map((date) => ({ queryKey: ['reservations', id, date], queryFn: () => booking.on(id, date) })),
    combine: (results) =>
      results
        .map((result, index) => ({
          date: dates[index]!,
          count: (result.data?.reservations ?? []).filter((reservation) => reservation.status === 'CONFIRMED').length,
        }))
        .filter(({ count }) => count > 0),
  })
  if (booked.length === 0) return null
  return (
    <div role="alert" className="notice notice--warn">
      <p>{t('hours.stillBooked')}</p>
      <ul className="list list--tight">
        {booked.map(({ date, count }) => (
          <li key={date}>
            <Link to={`/sala/${slug}/rezervacije?datum=${date}`}>
              {formatDay(date)} ({count})
            </Link>
          </li>
        ))}
      </ul>
    </div>
  )
}
