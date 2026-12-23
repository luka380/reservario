import { useDeferredValue } from 'react'
import type { MessageInitShape } from '@bufbuild/protobuf'
import { useTranslation } from 'react-i18next'
import { keepPreviousData, useQuery } from '@tanstack/react-query'
import { schedules } from '@/api/schedules'
import { ErrorNotice } from '@/components/ui'
import { instantOf, isoOf } from '@/lib/dates'
import { formatDay, formatTime } from '@/lib/format'
import { useHere } from '@/routes/here'
import type { BusinessDayWindow, DayPreview, PreviewDaysRequestSchema } from '@/api/gen/reservario/restaurant/v1/schedule_service_pb.js'

export const HORIZON = 60
const SHOWN = 8

export type Change = NonNullable<MessageInitShape<typeof PreviewDaysRequestSchema>['change']>

export function usePreview(change?: Change) {
  const { id } = useHere()
  const asked = useDeferredValue(JSON.stringify(change ?? null))
  return useQuery({
    queryKey: ['schedule-preview', id, asked],
    placeholderData: keepPreviousData,
    queryFn: () => schedules.preview(id, { days: HORIZON, change: (JSON.parse(asked) as Change | null) ?? undefined }),
  })
}

/** What the days ahead would look like with a change, before it is saved. */
export function Difference({ change }: { change: Change }) {
  const { t } = useTranslation()
  const preview = usePreview(change)
  if (preview.error) return <ErrorNotice error={preview.error} />
  const changed = preview.data?.days.filter((day) => day.changes && !day.protectedByHumanEdit) ?? []
  if (!preview.data) return null
  return (
    <section className="notice" aria-label={t('hours.effect')}>
      <strong>{t(changed.length === 0 ? 'hours.noEffect' : 'hours.effectCount', { count: changed.length })}</strong>
      <ul className="list list--tight small">
        {changed.slice(0, SHOWN).map((day) => (
          <ChangedDay key={isoOf(day.date)} day={day} />
        ))}
      </ul>
      {changed.length > SHOWN && <p className="small dim">{t('app.andMore', { count: changed.length - SHOWN })}</p>}
      {preview.data.protectedCount > 0 && <p className="small dim">{t('hours.protected', { count: preview.data.protectedCount })}</p>}
    </section>
  )
}

function ChangedDay({ day }: { day: DayPreview }) {
  const { t } = useTranslation()
  const { timezone } = useHere()
  const hours = (status: string, windows: BusinessDayWindow[]) =>
    status === 'OPEN'
      ? windows.map((window) => `${formatTime(instantOf(window.opensAt), timezone)}–${formatTime(instantOf(window.closesAt), timezone)}`).join(', ')
      : t(status === 'CLOSED' ? 'today.closed' : 'hours.unpublished')
  return (
    <li className="row row--between">
      <span>{formatDay(isoOf(day.date), 'short')}</span>
      <span>
        <span className="dim">{hours(day.currentStatus, day.currentWindows)}</span> → {hours(day.status, day.windows)}
      </span>
    </li>
  )
}
