import { useState } from 'react'
import { useTranslation } from 'react-i18next'
import { uuid } from '@/api/request'
import { schedules } from '@/api/schedules'
import { Button, ErrorNotice, Field, NumberInput, Sheet } from '@/components/ui'
import { isoOf, toBusinessDate } from '@/lib/dates'
import { useAction, useHere } from '@/routes/here'
import type { SchedulePlan } from '@/api/gen/reservario/restaurant/v1/schedule_service_pb.js'
import { Difference } from './Difference'

const STATUSES = ['ACTIVE', 'DRAFT', 'ARCHIVED']

export function PlanSheet({ plan, onClose }: { plan: SchedulePlan | null; onClose: () => void }) {
  const { t } = useTranslation()
  const { id } = useHere()
  const [form, setForm] = useState({
    name: plan?.name ?? t('hours.regular'),
    from: isoOf(plan?.activeFrom),
    to: isoOf(plan?.activeTo),
    priority: plan?.priority ?? 0,
    status: plan?.status ?? 'ACTIVE',
  })
  const request = {
    id: plan?.id && uuid(plan.id.value),
    name: form.name.trim(),
    priority: form.priority,
    status: form.status,
    activeFrom: form.from ? toBusinessDate(form.from) : undefined,
    activeTo: form.to ? toBusinessDate(form.to) : undefined,
  }
  const save = useAction(() => schedules.savePlan(id, request), { stale: ['schedule-plans', 'schedule-preview'], onDone: onClose })

  return (
    <Sheet title={t(plan ? 'hours.editPlan' : 'hours.addPlan')} onClose={onClose}>
      <form
        onSubmit={(event) => {
          event.preventDefault()
          save.mutate()
        }}
      >
        <Field label={t('hours.planName')}>
          <input className="input" required maxLength={120} value={form.name} onChange={(e) => setForm({ ...form, name: e.target.value })} />
        </Field>
        <div className="pair">
          <Field label={t('hours.activeFrom')} hint={t('hours.optional')}>
            <input className="input" type="date" value={form.from} onChange={(e) => setForm({ ...form, from: e.target.value })} />
          </Field>
          <Field label={t('hours.activeTo')} hint={t('hours.optional')}>
            <input className="input" type="date" min={form.from} value={form.to} onChange={(e) => setForm({ ...form, to: e.target.value })} />
          </Field>
        </div>
        <div className="pair">
          <Field label={t('hours.priorityLabel')} hint={t('hours.priorityHint')}>
            <NumberInput value={form.priority} onChange={(value) => setForm({ ...form, priority: value })} />
          </Field>
          <Field label={t('bookings.status')}>
            <select className="input" value={form.status} onChange={(e) => setForm({ ...form, status: e.target.value })}>
              {STATUSES.map((status) => (
                <option key={status} value={status}>
                  {t(`hours.planStatus.${status}`)}
                </option>
              ))}
            </select>
          </Field>
        </div>
        {plan && <Difference change={{ case: 'plan', value: request }} />}
        <ErrorNotice error={save.error} />
        <div className="row row--end">
          <Button onClick={onClose}>{t('app.cancel')}</Button>
          <Button type="submit" variant="primary" disabled={save.isPending}>
            {t('app.save')}
          </Button>
        </div>
      </form>
    </Sheet>
  )
}
