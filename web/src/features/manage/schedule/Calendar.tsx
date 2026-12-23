import { useState } from 'react'
import { useTranslation } from 'react-i18next'
import { useQuery } from '@tanstack/react-query'
import { schedules } from '@/api/schedules'
import { fromDay, newWindow, toRequest, WindowsEditor } from '@/components/WindowsEditor'
import { Badge, Button, Empty, ErrorNotice, Field, Loaded, Sheet } from '@/components/ui'
import { CloseDaySheet } from '@/features/staff/CloseDaySheet'
import { useFloorPlan } from '@/features/staff/useFloor'
import { addDays, instantOf, isoOf, msOf, todayIn, type IsoDate } from '@/lib/dates'
import { formatDay, formatTime } from '@/lib/format'
import { useAction, useHere } from '@/routes/here'
import type { BusinessDay } from '@/api/gen/reservario/restaurant/v1/schedule_service_pb.js'
import { HORIZON } from './Difference'

const STALE = ['days', 'day-grid', 'schedule-preview', 'timeline']

/** The published days. Any one of them can be made different from what the rules say. */
export function Calendar() {
  const { t } = useTranslation()
  const { id, timezone } = useHere()
  const today = todayIn(timezone)
  const days = useQuery({
    queryKey: ['days', id, today, 'calendar'],
    queryFn: () => schedules.days(id, today, addDays(today, HORIZON - 1)),
  })
  const [date, setDate] = useState<IsoDate | null>(null)

  return (
    <Loaded query={days}>
      {({ days: published }) => {
        if (published.length === 0) return <Empty title={t('hours.nothingPublished')} hint={t('hours.nothingPublishedHint')} />
        const chosen = published.find((day) => isoOf(day.date) === date)
        return (
          <>
            <p className="dim flush">{t('hours.calendarHint')}</p>
            <div className="days">
              {published.map((day) => (
                <button
                  key={isoOf(day.date)}
                  type="button"
                  className={`day${day.status === 'CLOSED' ? ' day--closed' : ''}${day.source === 'MATERIALIZED' ? '' : ' day--protected'}`}
                  onClick={() => setDate(isoOf(day.date))}
                >
                  <strong>{formatDay(isoOf(day.date), 'short')}</strong>
                  <Hours day={day} />
                  {day.note && <div className="dim note">{day.note}</div>}
                  {day.source !== 'MATERIALIZED' && <Badge tone="warn">{t(`hours.source.${day.source}`)}</Badge>}
                </button>
              ))}
            </div>
            {date && chosen && <DaySheet key={date} day={chosen} onClose={() => setDate(null)} />}
          </>
        )
      }}
    </Loaded>
  )
}

function Hours({ day }: { day: BusinessDay }) {
  const { t } = useTranslation()
  const { timezone } = useHere()
  if (day.status === 'CLOSED') return <div className="dim">{t('today.closed')}</div>
  return day.windows.map((window) => (
    <div key={msOf(window.opensAt)} className="num">
      {formatTime(instantOf(window.opensAt), timezone)}–{formatTime(instantOf(window.closesAt), timezone)}
    </div>
  ))
}

function DaySheet({ day, onClose }: { day: BusinessDay; onClose: () => void }) {
  const { t } = useTranslation()
  const { id, timezone, can } = useHere()
  const date = isoOf(day.date)
  const areas = useFloorPlan().data?.areas ?? []
  const [windows, setWindows] = useState(() =>
    day.windows.length > 0 ? day.windows.map((window) => fromDay(window, timezone)) : [newWindow(t('hours.dinner'))],
  )
  const [note, setNote] = useState(day.note)
  const [closing, setClosing] = useState(false)
  const save = useAction(() => schedules.override(id, date, { status: 'OPEN', note: note.trim(), windows: toRequest(windows) }), {
    stale: STALE,
    onDone: onClose,
  })
  const reset = useAction(() => schedules.reset(id, date), { stale: STALE, onDone: onClose })
  const refused = !can('schedule:override:future') && t('errors.PERMISSION_DENIED')

  if (closing) {
    return <CloseDaySheet date={date} close={(why) => schedules.override(id, date, { status: 'CLOSED', note: why })} onClose={onClose} />
  }
  return (
    <Sheet title={formatDay(date)} wide onClose={onClose}>
      <form
        className="stack"
        onSubmit={(event) => {
          event.preventDefault()
          save.mutate()
        }}
      >
        {day.source !== 'MATERIALIZED' && (
          <div className="notice row row--between">
            <span>{t('hours.differsFromRules')}</span>
            <Button small disabled={reset.isPending} disabledReason={refused} onClick={() => reset.mutate()}>
              {t('hours.reset')}
            </Button>
          </div>
        )}
        <WindowsEditor windows={windows} areas={areas} onChange={setWindows} />
        <Field label={t('hours.note')} hint={t('hours.noteHint')}>
          <input className="input" maxLength={500} value={note} onChange={(e) => setNote(e.target.value)} />
        </Field>
        <ErrorNotice error={save.error ?? reset.error} />
        <div className="row row--between">
          <Button variant="danger" disabledReason={refused} onClick={() => setClosing(true)}>
            {t('today.close')}
          </Button>
          <div className="row">
            <Button onClick={onClose}>{t('app.cancel')}</Button>
            <Button type="submit" variant="primary" disabled={save.isPending || windows.length === 0} disabledReason={refused}>
              {t(day.status === 'CLOSED' ? 'hours.openDay' : 'app.save')}
            </Button>
          </div>
        </div>
      </form>
    </Sheet>
  )
}
