import { useParams } from 'react-router-dom'
import { useTranslation } from 'react-i18next'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { restaurants, schedules } from '@/api/endpoints'
import { formatBusinessDate } from '@/lib/format'
import { Button, ErrorNotice, Panel, Spinner } from '@/components/ui'
import type { ScheduleRule } from '@/api/gen/reservario/restaurant/v1/schedule_service_pb.js'

const WEEKDAYS = ['Pon', 'Uto', 'Sre', 'Čet', 'Pet', 'Sub', 'Ned']

/**
 * The schedule, and what changing it would do.
 *
 * The preview is the point of this screen. Re-running the rules rewrites up to sixty days,
 * and a manager should see how many before pressing the button — including the ones a human
 * edited, which materialisation deliberately leaves alone. Without that count, "apply"
 * feels like a gamble and nobody presses it.
 */
export default function ScheduleEditor() {
  const { slug = '' } = useParams()
  const { t } = useTranslation()
  const queryClient = useQueryClient()

  const restaurant = useQuery({ queryKey: ['restaurant', slug], queryFn: () => restaurants.get(slug) })
  const restaurantId = restaurant.data?.id?.value

  const plans = useQuery({
    queryKey: ['schedule-plans', restaurantId],
    enabled: Boolean(restaurantId),
    queryFn: () => schedules.plans(restaurantId!),
  })

  const preview = useQuery({
    queryKey: ['schedule-preview', restaurantId],
    enabled: Boolean(restaurantId),
    queryFn: () => schedules.preview(restaurantId!, 60),
  })

  const materialize = useMutation({
    mutationFn: () => schedules.materialize(restaurantId!, 60),
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: ['schedule-preview', restaurantId] })
      void queryClient.invalidateQueries({ queryKey: ['days', restaurantId] })
    },
  })

  if (restaurant.isPending) return <Spinner />
  if (restaurant.error) return <ErrorNotice error={restaurant.error} />

  return (
    <div style={{ display: 'grid', gridTemplateColumns: 'minmax(0, 380px) minmax(0, 1fr)', gap: 'var(--sp-4)', padding: 'var(--sp-4)', alignItems: 'start' }}>
      <Panel title={t('schedule.plans')}>
        {plans.isPending && <Spinner />}
        {plans.error != null && <ErrorNotice error={plans.error} />}
        {plans.data?.plans.map((plan) => (
          <div key={plan.id?.value} style={{ marginBottom: 'var(--sp-4)' }}>
            <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'baseline' }}>
              <strong>{plan.name}</strong>
              <span style={{ color: 'var(--c-text-dim)', fontSize: 'var(--fs-sm)' }}>#{plan.priority}</span>
            </div>
            {plan.rules.map((rule) => (
              <RuleRow key={rule.id?.value} rule={rule} />
            ))}
          </div>
        ))}
        {plans.data?.plans.length === 0 && <p style={{ color: 'var(--c-text-dim)' }}>{t('app.none')}</p>}
      </Panel>

      <Panel
        title={t('schedule.preview', { days: 60 })}
        actions={
          <Button variant="primary" disabled={materialize.isPending} onClick={() => materialize.mutate()}>
            {t('schedule.materialize')}
          </Button>
        }
      >
        {preview.isPending && <Spinner />}
        {preview.error != null && <ErrorNotice error={preview.error} />}
        {materialize.error != null && <ErrorNotice error={materialize.error} />}

        {preview.data && (
          <p style={{ background: 'var(--c-surface)', padding: 'var(--sp-3)', borderRadius: 'var(--radius)' }}>
            {t('schedule.diff', {
              changed: preview.data.changedCount,
              total: preview.data.days.length,
              protected: preview.data.protectedCount,
            })}
          </p>
        )}

        <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fill, minmax(120px, 1fr))', gap: 'var(--sp-2)' }}>
          {preview.data?.days.map((day) => (
            <div
              key={formatBusinessDate(day.date)}
              style={{
                border: '1px solid var(--c-border)',
                borderLeft: `4px solid ${day.protectedByHumanEdit ? 'var(--c-warn)' : day.changes ? 'var(--c-accent)' : 'var(--c-border)'}`,
                borderRadius: 'var(--radius)',
                padding: 'var(--sp-2)',
                background: day.status === 'CLOSED' ? 'var(--c-surface-2)' : 'var(--c-bg)',
                fontSize: 'var(--fs-sm)',
              }}
            >
              <strong>{formatBusinessDate(day.date)}</strong>
              <div style={{ color: 'var(--c-text-dim)' }}>
                {day.status === 'CLOSED' ? t('schedule.closedDay') : day.resolvedFrom}
              </div>
              {day.protectedByHumanEdit && (
                <div style={{ color: 'var(--c-warn)' }}>{t('schedule.source.TODAY_EDIT')}</div>
              )}
            </div>
          ))}
        </div>
      </Panel>
    </div>
  )
}

/** A rule, said the way a manager would say it out loud. */
function RuleRow({ rule }: { rule: ScheduleRule }) {
  const { t } = useTranslation()

  const when =
    rule.recurrence === 'WEEKLY'
      ? WEEKDAYS.filter((_, index) => (rule.weekdayMask & (1 << index)) !== 0).join(', ')
      : rule.recurrence === 'DATE'
        ? formatBusinessDate(rule.specificDate)
        : rule.recurrence === 'DATE_RANGE'
          ? `${formatBusinessDate(rule.rangeFrom)} – ${formatBusinessDate(rule.rangeTo)}`
          : t('schedule.recurrence.DAILY')

  return (
    <div style={{ padding: 'var(--sp-2) 0', borderTop: '1px solid var(--c-border)' }}>
      <div style={{ display: 'flex', justifyContent: 'space-between' }}>
        <span>{when}</span>
        {rule.isClosed && <span style={{ color: 'var(--c-danger)' }}>{t('schedule.closedDay')}</span>}
      </div>
      {rule.windows.map((window) => (
        <div key={window.id?.value} style={{ color: 'var(--c-text-dim)', fontSize: 'var(--fs-sm)' }}>
          {window.name} · {window.opensAt}–{window.closesAt} ·{' '}
          {t(`schedule.slotMode.${window.slotMode}`, { defaultValue: window.slotMode })}
          {window.slotMode === 'FIXED' && ` · ${window.slotIntervalMinutes} min`}
        </div>
      ))}
      {rule.note && <em style={{ color: 'var(--c-text-dim)', fontSize: 'var(--fs-sm)' }}>{rule.note}</em>}
    </div>
  )
}
