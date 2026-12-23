import { useState } from 'react'
import { useTranslation } from 'react-i18next'
import { useQuery } from '@tanstack/react-query'
import { uuid, uuids } from '@/api/request'
import { schedules } from '@/api/schedules'
import { fromDay, toRequest, WindowsEditor } from '@/components/WindowsEditor'
import { Badge, Button, Empty, ErrorNotice, Field, Loaded, Page, Panel, Sheet } from '@/components/ui'
import { instantOf, msOf, type IsoDate } from '@/lib/dates'
import { formatDay, formatTime } from '@/lib/format'
import { useAction, useHere, useServiceDate } from '@/routes/here'
import type { BusinessDay } from '@/api/gen/reservario/restaurant/v1/schedule_service_pb.js'
import { CloseDaySheet } from './CloseDaySheet'
import { useFloorPlan } from './useFloor'

const DAY = ['days', 'day-grid', 'reservations', 'timeline']

/** What the staff may change about the day they are working, and nothing about any other. */
export default function Today() {
  const { t } = useTranslation()
  const { id } = useHere()
  const date = useServiceDate()
  const day = useQuery({ queryKey: ['days', id, date, date], queryFn: () => schedules.days(id, date, date) })
  return (
    <Page title={t('pages.today')} subtitle={formatDay(date)} width="narrow">
      <Loaded query={day}>{({ days }) => <DayPanels day={days[0]} date={date} />}</Loaded>
    </Page>
  )
}

function DayPanels({ day, date }: { day: BusinessDay | undefined; date: IsoDate }) {
  const { t } = useTranslation()
  const { id, timezone } = useHere()
  const [editing, setEditing] = useState(false)
  const [closing, setClosing] = useState(false)
  const open = day?.status === 'OPEN'
  const reopen = useAction(() => schedules.editToday(id, { status: 'OPEN', note: '' }), { stale: DAY })

  return (
    <>
      <Panel title={t('today.hours')} actions={<Badge tone={open ? 'ok' : 'warn'}>{t(open ? 'today.open' : 'today.closed')}</Badge>}>
        <div className="stack">
          {day && day.windows.length > 0 ? (
            <ul className="list list--tight">
              {day.windows.map((window) => (
                <li key={msOf(window.opensAt)} className="row row--between">
                  <strong>{window.name}</strong>
                  <span className="num">
                    {formatTime(instantOf(window.opensAt), timezone)}–{formatTime(instantOf(window.closesAt), timezone)}
                    <span className="dim"> · {t('today.lastSeating', { time: formatTime(instantOf(window.lastSeatingAt), timezone) })}</span>
                  </span>
                </li>
              ))}
            </ul>
          ) : (
            <Empty title={t('today.noHours')} />
          )}
          {day?.note && <p className="flush">{day.note}</p>}
          <ErrorNotice error={reopen.error} />
          <div className="row">
            <Button onClick={() => setEditing(true)}>{t('today.changeHours')}</Button>
            {open && (
              <Button variant="danger" onClick={() => setClosing(true)}>
                {t('today.close')}
              </Button>
            )}
            {!open && day && day.windows.length > 0 && (
              <Button variant="primary" disabled={reopen.isPending} onClick={() => reopen.mutate()}>
                {t('today.reopen')}
              </Button>
            )}
          </div>
        </div>
      </Panel>
      <TablesToday day={day} />
      {editing && <HoursSheet day={day} onClose={() => setEditing(false)} />}
      {closing && (
        <CloseDaySheet date={date} close={(note) => schedules.editToday(id, { status: 'CLOSED', note })} onClose={() => setClosing(false)} />
      )}
    </>
  )
}

function HoursSheet({ day, onClose }: { day: BusinessDay | undefined; onClose: () => void }) {
  const { t } = useTranslation()
  const { id, timezone } = useHere()
  const plan = useFloorPlan()
  const [windows, setWindows] = useState(() => day?.windows.map((window) => fromDay(window, timezone)) ?? [])
  const [note, setNote] = useState(day?.note ?? '')
  const save = useAction(() => schedules.editToday(id, { status: 'OPEN', note, windows: toRequest(windows) }), { stale: DAY, onDone: onClose })
  return (
    <Sheet title={t('today.changeHours')} wide onClose={onClose}>
      <form
        className="stack"
        onSubmit={(event) => {
          event.preventDefault()
          save.mutate()
        }}
      >
        <WindowsEditor windows={windows} areas={plan.data?.areas ?? []} onChange={setWindows} />
        <Field label={t('today.note')} hint={t('hours.noteHint')}>
          <input className="input" maxLength={500} value={note} onChange={(e) => setNote(e.target.value)} />
        </Field>
        <p className="dim flush">{t('today.bookingsStay')}</p>
        <ErrorNotice error={save.error} />
        <div className="row row--end">
          <Button onClick={onClose}>{t('app.cancel')}</Button>
          <Button type="submit" variant="primary" disabled={save.isPending || windows.length === 0}>
            {t('app.save')}
          </Button>
        </div>
      </form>
    </Sheet>
  )
}

/** Tables taken out for today, and spare ones brought in. Tomorrow everything is as it was. */
function TablesToday({ day }: { day: BusinessDay | undefined }) {
  const { t } = useTranslation()
  const { id } = useHere()
  const plan = useFloorPlan()
  const [form, setForm] = useState({ tableId: '', reason: '' })
  const add = useAction(
    (kind: 'CLOSED' | 'ADDED') =>
      schedules.editToday(id, { exceptions: [{ tableId: uuid(form.tableId), kind, reason: form.reason.trim() }] }),
    { stale: DAY, onDone: () => setForm({ tableId: '', reason: '' }) },
  )
  const clear = useAction((tableId: string) => schedules.editToday(id, { clearedTableIds: uuids([tableId]) }), { stale: DAY })

  return (
    <Panel title={t('today.tables')}>
      <Loaded query={plan}>
        {({ tables }) => {
          const exceptions = day?.exceptions ?? []
          const others = tables.filter((table) => table.status !== 'RETIRED' && !exceptions.some((e) => e.tableId?.value === table.id?.value))
          const chosen = tables.find((table) => table.id?.value === form.tableId)
          const spare = chosen?.status === 'OUT_OF_SERVICE'
          return (
            <div className="stack">
              {exceptions.length === 0 && <p className="dim flush">{t('today.allTables')}</p>}
              <ul className="list list--tight">
                {exceptions.map((exception) => (
                  <li key={exception.tableId?.value} className="row row--between">
                    <span>
                      <strong>{tables.find((table) => table.id?.value === exception.tableId?.value)?.label ?? '—'}</strong>{' '}
                      {t(`today.kind.${exception.kind}`)}
                      {exception.reason && <span className="dim"> · {exception.reason}</span>}
                    </span>
                    <Button small disabled={clear.isPending} onClick={() => clear.mutate(exception.tableId!.value)}>
                      {t('today.backToNormal')}
                    </Button>
                  </li>
                ))}
              </ul>
              {day && others.length > 0 && (
                <form
                  onSubmit={(event) => {
                    event.preventDefault()
                    add.mutate(spare ? 'ADDED' : 'CLOSED')
                  }}
                >
                  <div className="pair">
                    <Field label={t('today.table')}>
                      <select className="input" required value={form.tableId} onChange={(e) => setForm({ ...form, tableId: e.target.value })}>
                        <option value="">{t('app.choose')}</option>
                        {others.map((table) => (
                          <option key={table.id?.value} value={table.id?.value}>
                            {table.label}
                            {table.status === 'OUT_OF_SERVICE' ? ` (${t('today.spare')})` : ''}
                          </option>
                        ))}
                      </select>
                    </Field>
                    <Field label={t('today.reason')}>
                      <input className="input" maxLength={200} value={form.reason} onChange={(e) => setForm({ ...form, reason: e.target.value })} />
                    </Field>
                  </div>
                  <Button type="submit" disabled={add.isPending || !form.tableId}>
                    {t(spare ? 'today.addTable' : 'today.closeTable')}
                  </Button>
                </form>
              )}
              <ErrorNotice error={add.error ?? clear.error} />
            </div>
          )
        }}
      </Loaded>
    </Panel>
  )
}
