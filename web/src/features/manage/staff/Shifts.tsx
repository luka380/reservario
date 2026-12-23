import { useState } from 'react'
import { useTranslation } from 'react-i18next'
import { useQueries, useQuery } from '@tanstack/react-query'
import { at, uuid } from '@/api/request'
import { staff } from '@/api/staff'
import { Badge, Button, Confirm, ErrorNotice, Field, Panel, Sheet, Spinner } from '@/components/ui'
import { useFloorPlan } from '@/features/staff/useFloor'
import { addDays, clockIn, instantAt, instantOf, isoOf, todayIn, weekdayOf, type IsoDate } from '@/lib/dates'
import { formatDay, formatTime } from '@/lib/format'
import { useAction, useHere } from '@/routes/here'
import type { Assignment, DayRoster, Shift } from '@/api/gen/reservario/restaurant/v1/staff_service_pb.js'
import { POSITIONS } from './People'

const STALE = ['roster', 'timeline']
const WEEK = [0, 1, 2, 3, 4, 5, 6]

/** Who works when, a week at a time. Staff see a shift only once it has been published. */
export function Shifts() {
  const { t } = useTranslation()
  const { id, timezone, can } = useHere()
  const today = todayIn(timezone)
  const [monday, setMonday] = useState(() => addDays(today, -weekdayOf(today)))
  const week = useQueries({
    queries: WEEK.map((offset) => {
      const date = addDays(monday, offset)
      return { queryKey: ['roster', id, date], queryFn: () => staff.roster(id, date) }
    }),
  })
  const failed = week.find((day) => day.error)
  const mayPlan = can('shift:manage')

  return (
    <>
      <div className="row">
        <Button small aria-label={t('staff.previousWeek')} onClick={() => setMonday(addDays(monday, -7))}>
          ←
        </Button>
        <strong>
          {formatDay(monday, 'short')} – {formatDay(addDays(monday, 6), 'short')}
        </strong>
        <Button small aria-label={t('staff.nextWeek')} onClick={() => setMonday(addDays(monday, 7))}>
          →
        </Button>
        <Button small onClick={() => setMonday(addDays(today, -weekdayOf(today)))}>
          {t('staff.thisWeek')}
        </Button>
      </div>
      {failed && <ErrorNotice error={failed.error} onRetry={() => week.forEach((day) => void day.refetch())} />}
      {WEEK.map((offset) => {
        const date = addDays(monday, offset)
        const roster = week[offset]?.data
        return roster ? <Day key={date} date={date} roster={roster} mayPlan={mayPlan} past={date < today} /> : !failed && <Spinner key={date} />
      })}
    </>
  )
}

function Day({ date, roster, mayPlan, past }: { date: IsoDate; roster: DayRoster; mayPlan: boolean; past: boolean }) {
  const { t } = useTranslation()
  const { id } = useHere()
  const [planning, setPlanning] = useState(false)
  const shifts = roster.shifts.filter((shift) => shift.status !== 'CANCELLED')
  const drafts = shifts.filter((shift) => shift.status !== 'PUBLISHED').length
  const publish = useAction(() => staff.publishShifts(id, date), { stale: STALE })

  return (
    <Panel
      title={formatDay(date)}
      actions={
        mayPlan &&
        !past && (
          <>
            {drafts > 0 && (
              <Button small variant="primary" disabled={publish.isPending} onClick={() => publish.mutate()}>
                {t('staff.publish', { count: drafts })}
              </Button>
            )}
            <Button small onClick={() => setPlanning(true)}>
              {t('staff.addShift')}
            </Button>
          </>
        )
      }
    >
      <ErrorNotice error={publish.error} />
      {shifts.length === 0 && <p className="dim flush">{t('staff.noShifts')}</p>}
      <ul className="list list--tight">
        {shifts.map((shift) => (
          <ShiftRow key={shift.id?.value} shift={shift} roster={roster} past={past} />
        ))}
      </ul>
      {planning && <ShiftSheet date={date} onClose={() => setPlanning(false)} />}
    </Panel>
  )
}

function ShiftRow({ shift, roster, past }: { shift: Shift; roster: DayRoster; past: boolean }) {
  const { t } = useTranslation()
  const { id, timezone, can } = useHere()
  const [open, setOpen] = useState<'assign' | 'cancel' | null>(null)
  const plan = useFloorPlan().data
  const cancel = useAction(() => staff.cancelShift(id, shift.id!.value), { stale: STALE, onDone: () => setOpen(null) })
  const release = useAction((assignmentId: string) => staff.unassign(id, assignmentId), { stale: STALE })

  const nameOf = ({ scopeType, scopeId }: Assignment) => {
    const places = { TABLE: plan?.tables, AREA: plan?.areas, SECTION: roster.sections }[scopeType] ?? []
    const place = places.find((each) => each.id?.value === scopeId?.value)
    return place && ('label' in place ? place.label : place.name)
  }
  const covered = roster.assignments.filter((assignment) => assignment.shiftId?.value === shift.id?.value)

  return (
    <li>
      <div className="row row--between">
        <span>
          <strong>{shift.staffDisplayName}</strong>{' '}
          <span className="num">
            {formatTime(instantOf(shift.startsAt), timezone)}–{formatTime(instantOf(shift.endsAt), timezone)}
          </span>{' '}
          <span className="dim">{t(`staff.position.${shift.position}`)}</span>{' '}
          <Badge tone={shift.status === 'PUBLISHED' ? 'ok' : 'warn'}>{t(`staff.shiftStatus.${shift.status}`)}</Badge>
        </span>
        {!past && (
          <span className="row">
            {can('assignment:manage') && (
              <Button small onClick={() => setOpen('assign')}>
                {t('staff.assign')}
              </Button>
            )}
            {can('shift:manage') && (
              <Button small variant="danger" onClick={() => setOpen('cancel')}>
                {t('staff.cancelShift')}
              </Button>
            )}
          </span>
        )}
      </div>
      {covered.length > 0 && (
        <div className="row small">
          {covered.map((assignment) => {
            const name = nameOf(assignment) ?? '—'
            return (
              <span key={assignment.id?.value} className="badge">
                {name}{' '}
                <span className="num">
                  {formatTime(instantOf(assignment.from), timezone)}–{formatTime(instantOf(assignment.to), timezone)}
                </span>
                {can('assignment:manage') && !past && (
                  <button
                    type="button"
                    className="button button--quiet button--small"
                    aria-label={t('staff.release', { name })}
                    disabled={release.isPending}
                    onClick={() => release.mutate(assignment.id!.value)}
                  >
                    ×
                  </button>
                )}
              </span>
            )
          })}
        </div>
      )}
      <ErrorNotice error={release.error} />
      {open === 'assign' && <AssignSheet shift={shift} roster={roster} onClose={() => setOpen(null)} />}
      {open === 'cancel' && (
        <Confirm
          title={`${t('staff.cancelShift')}: ${shift.staffDisplayName}`}
          confirm={t('staff.cancelShift')}
          busy={cancel.isPending}
          error={cancel.error}
          onConfirm={() => cancel.mutate()}
          onClose={() => setOpen(null)}
        >
          {shift.status === 'PUBLISHED' && <p className="flush">{t('staff.cancelShiftHint')}</p>}
        </Confirm>
      )}
    </li>
  )
}

/** The moment a time stands for on a business date, where a time before the start is after midnight. */
const endAfter = (date: IsoDate, startsAt: string, endsAt: string, timezone: string) =>
  instantAt(endsAt <= startsAt ? addDays(date, 1) : date, endsAt, timezone)

function ShiftSheet({ date, onClose }: { date: IsoDate; onClose: () => void }) {
  const { t } = useTranslation()
  const { id, timezone } = useHere()
  const people = useQuery({ queryKey: ['staff', id, false], queryFn: () => staff.list(id, false) })
  const members = people.data?.staff ?? []
  const [form, setForm] = useState({ staffId: '', startsAt: '16:00', endsAt: '00:00', position: '' })
  const save = useAction(
    () =>
      staff.planShift(id, {
        staffId: form.staffId,
        date,
        startsAt: instantAt(date, form.startsAt, timezone),
        endsAt: endAfter(date, form.startsAt, form.endsAt, timezone),
        position: form.position,
      }),
    { stale: STALE, onDone: onClose },
  )
  return (
    <Sheet title={`${t('staff.addShift')} · ${formatDay(date, 'short')}`} onClose={onClose}>
      <form
        onSubmit={(event) => {
          event.preventDefault()
          save.mutate()
        }}
      >
        <ErrorNotice error={people.error} />
        {people.data && members.length === 0 && <p className="notice notice--warn">{t('staff.nobodyYet')}</p>}
        <Field label={t('staff.person')}>
          <select
            className="input"
            required
            value={form.staffId}
            onChange={(e) => setForm({ ...form, staffId: e.target.value, position: members.find((one) => one.id?.value === e.target.value)?.position ?? '' })}
          >
            <option value="">{t('app.choose')}</option>
            {members.map((member) => (
              <option key={member.id?.value} value={member.id?.value}>
                {member.displayName}
              </option>
            ))}
          </select>
        </Field>
        <div className="pair">
          <Field label={t('app.fromTime')}>
            <input className="input" type="time" required value={form.startsAt} onChange={(e) => setForm({ ...form, startsAt: e.target.value })} />
          </Field>
          <Field label={t('app.toTime')} hint={form.endsAt <= form.startsAt ? t('hours.nextDay') : undefined}>
            <input className="input" type="time" required value={form.endsAt} onChange={(e) => setForm({ ...form, endsAt: e.target.value })} />
          </Field>
          <Field label={t('staff.positionLabel')}>
            <select className="input" value={form.position} onChange={(e) => setForm({ ...form, position: e.target.value })}>
              {POSITIONS.map((position) => (
                <option key={position} value={position}>
                  {t(`staff.position.${position}`)}
                </option>
              ))}
            </select>
          </Field>
        </div>
        <ErrorNotice error={save.error} />
        <div className="row row--end">
          <Button onClick={onClose}>{t('app.cancel')}</Button>
          <Button type="submit" variant="primary" disabled={save.isPending || !form.staffId}>
            {t('app.save')}
          </Button>
        </div>
      </form>
    </Sheet>
  )
}

function AssignSheet({ shift, roster, onClose }: { shift: Shift; roster: DayRoster; onClose: () => void }) {
  const { t } = useTranslation()
  const { id, timezone } = useHere()
  const plan = useFloorPlan().data
  const starts = clockIn(instantOf(shift.startsAt)!, timezone)
  const ends = clockIn(instantOf(shift.endsAt)!, timezone)
  const [form, setForm] = useState({ scope: '', from: starts, to: ends })
  const date = isoOf(shift.businessDate)
  const from = instantAt(form.from < starts ? addDays(date, 1) : date, form.from, timezone)
  const to = endAfter(date, starts, form.to, timezone)

  const assign = useAction(
    () => {
      const [scopeType = '', scopeId = ''] = form.scope.split(':')
      return staff.assign(id, { shiftId: shift.id, scopeType, scopeId: uuid(scopeId), from: at(from), to: at(to) })
    },
    { stale: STALE, onDone: onClose },
  )
  const groups: [string, string, { id: string; name: string }[]][] = [
    ['SECTION', t('staff.sections'), roster.sections.map((section) => ({ id: section.id!.value, name: section.name }))],
    ['AREA', t('plan.areas'), (plan?.areas ?? []).map((area) => ({ id: area.id!.value, name: area.name }))],
    ['TABLE', t('plan.tables'), (plan?.tables ?? []).filter((table) => table.status !== 'RETIRED').map((table) => ({ id: table.id!.value, name: table.label }))],
  ]
  return (
    <Sheet title={`${t('staff.assign')}: ${shift.staffDisplayName}`} onClose={onClose}>
      <form
        onSubmit={(event) => {
          event.preventDefault()
          assign.mutate()
        }}
      >
        <Field label={t('staff.covers')}>
          <select className="input" required value={form.scope} onChange={(e) => setForm({ ...form, scope: e.target.value })}>
            <option value="">{t('app.choose')}</option>
            {groups
              .filter(([, , places]) => places.length > 0)
              .map(([type, name, places]) => (
                <optgroup key={type} label={name}>
                  {places.map((place) => (
                    <option key={place.id} value={`${type}:${place.id}`}>
                      {place.name}
                    </option>
                  ))}
                </optgroup>
              ))}
          </select>
        </Field>
        <div className="pair">
          <Field label={t('app.fromTime')}>
            <input className="input" type="time" required value={form.from} onChange={(e) => setForm({ ...form, from: e.target.value })} />
          </Field>
          <Field label={t('app.toTime')}>
            <input className="input" type="time" required value={form.to} onChange={(e) => setForm({ ...form, to: e.target.value })} />
          </Field>
        </div>
        <ErrorNotice error={assign.error} />
        <div className="row row--end">
          <Button onClick={onClose}>{t('app.cancel')}</Button>
          <Button type="submit" variant="primary" disabled={assign.isPending || !form.scope}>
            {t('app.save')}
          </Button>
        </div>
      </form>
    </Sheet>
  )
}
