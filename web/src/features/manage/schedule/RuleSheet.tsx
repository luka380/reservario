import { useState } from 'react'
import { useTranslation } from 'react-i18next'
import { uuid } from '@/api/request'
import { schedules } from '@/api/schedules'
import { fromRule, newWindow, toRequest, WindowsEditor } from '@/components/WindowsEditor'
import { Button, Check, Confirm, ErrorNotice, Field, Sheet } from '@/components/ui'
import { isoOf, toBusinessDate } from '@/lib/dates'
import { weekdayName } from '@/lib/format'
import { useAction, useHere } from '@/routes/here'
import type { SchedulePlan, ScheduleRule } from '@/api/gen/reservario/restaurant/v1/schedule_service_pb.js'
import { useFloorPlan } from '@/features/staff/useFloor'
import { Difference } from './Difference'

const RECURRENCES = ['DAILY', 'WEEKLY', 'DATE', 'DATE_RANGE']
const STALE = ['schedule-plans', 'schedule-preview']

export function RuleSheet({ plan, rule, onClose }: { plan: SchedulePlan; rule: ScheduleRule | null; onClose: () => void }) {
  const { t } = useTranslation()
  const { id } = useHere()
  const areas = useFloorPlan().data?.areas ?? []
  const [form, setForm] = useState({
    recurrence: rule?.recurrence ?? 'DAILY',
    weekdayMask: rule?.weekdayMask ?? 0,
    date: isoOf(rule?.specificDate),
    from: isoOf(rule?.rangeFrom),
    to: isoOf(rule?.rangeTo),
    closed: rule?.isClosed ?? false,
    note: rule?.note ?? '',
  })
  const [windows, setWindows] = useState(() => rule?.windows.map(fromRule) ?? [newWindow(t('hours.dinner'))])
  const [deleting, setDeleting] = useState(false)

  const complete =
    (form.recurrence !== 'WEEKLY' || form.weekdayMask > 0) &&
    (form.recurrence !== 'DATE' || form.date !== '') &&
    (form.recurrence !== 'DATE_RANGE' || (form.from !== '' && form.to >= form.from)) &&
    (form.closed || (windows.length > 0 && windows.every((window) => window.name.trim() && window.opensAt && window.closesAt)))

  const planId = plan.id!.value
  const request = {
    planId: uuid(planId),
    id: rule?.id && uuid(rule.id.value),
    recurrence: form.recurrence,
    weekdayMask: form.recurrence === 'WEEKLY' ? form.weekdayMask : 0,
    specificDate: form.recurrence === 'DATE' && form.date ? toBusinessDate(form.date) : undefined,
    rangeFrom: form.recurrence === 'DATE_RANGE' && form.from ? toBusinessDate(form.from) : undefined,
    rangeTo: form.recurrence === 'DATE_RANGE' && form.to ? toBusinessDate(form.to) : undefined,
    // Never below the others: a holiday has to win against the working week, and does so by being one date.
    priority: rule?.priority ?? Math.max(0, ...plan.rules.map((other) => other.priority)),
    isClosed: form.closed,
    note: form.note.trim(),
    windows: form.closed ? [] : toRequest(windows),
  }
  const save = useAction(() => schedules.saveRule(id, planId, request), { stale: STALE, onDone: onClose })
  const remove = useAction(() => schedules.deleteRule(id, rule!.id!.value), { stale: STALE, onDone: onClose })

  return (
    <Sheet title={t(rule ? 'hours.editRule' : 'hours.addRule')} wide onClose={onClose}>
      <form
        className="stack"
        onSubmit={(event) => {
          event.preventDefault()
          save.mutate()
        }}
      >
        <Field label={t('hours.when')}>
          <select className="input" value={form.recurrence} onChange={(e) => setForm({ ...form, recurrence: e.target.value })}>
            {RECURRENCES.map((recurrence) => (
              <option key={recurrence} value={recurrence}>
                {t(`hours.recurrence.${recurrence}`)}
              </option>
            ))}
          </select>
        </Field>
        {form.recurrence === 'WEEKLY' && (
          <div className="row" role="group" aria-label={t('hours.weekdays')}>
            {[0, 1, 2, 3, 4, 5, 6].map((day) => (
              <Button
                key={day}
                small
                aria-label={weekdayName(day, 'long')}
                aria-pressed={(form.weekdayMask & (1 << day)) !== 0}
                onClick={() => setForm({ ...form, weekdayMask: form.weekdayMask ^ (1 << day) })}
              >
                {weekdayName(day)}
              </Button>
            ))}
          </div>
        )}
        {form.recurrence === 'DATE' && (
          <Field label={t('booking.date')}>
            <input className="input" type="date" required value={form.date} onChange={(e) => setForm({ ...form, date: e.target.value })} />
          </Field>
        )}
        {form.recurrence === 'DATE_RANGE' && (
          <div className="pair">
            <Field label={t('app.fromDate')}>
              <input className="input" type="date" required value={form.from} onChange={(e) => setForm({ ...form, from: e.target.value })} />
            </Field>
            <Field label={t('app.toDate')}>
              <input className="input" type="date" required min={form.from} value={form.to} onChange={(e) => setForm({ ...form, to: e.target.value })} />
            </Field>
          </div>
        )}
        <Check label={t('hours.closedThen')} checked={form.closed} onChange={(closed) => setForm({ ...form, closed })} />
        {!form.closed && <WindowsEditor windows={windows} areas={areas} onChange={setWindows} />}
        <Field label={t('hours.note')} hint={t('hours.noteHint')}>
          <input className="input" maxLength={500} value={form.note} onChange={(e) => setForm({ ...form, note: e.target.value })} />
        </Field>
        {complete && <Difference change={{ case: 'rule', value: request }} />}
        <ErrorNotice error={save.error} />
        <div className="row row--between">
          {rule ? (
            <Button variant="danger" onClick={() => setDeleting(true)}>
              {t('hours.deleteRule')}
            </Button>
          ) : (
            <span />
          )}
          <div className="row">
            <Button onClick={onClose}>{t('app.cancel')}</Button>
            <Button type="submit" variant="primary" disabled={save.isPending || !complete}>
              {t('app.save')}
            </Button>
          </div>
        </div>
      </form>
      {deleting && rule && (
        <Confirm
          title={t('hours.deleteRule')}
          confirm={t('hours.deleteRule')}
          busy={remove.isPending}
          error={remove.error}
          onConfirm={() => remove.mutate()}
          onClose={() => setDeleting(false)}
        >
          <Difference change={{ case: 'deletedRuleId', value: uuid(rule.id!.value) }} />
        </Confirm>
      )}
    </Sheet>
  )
}
