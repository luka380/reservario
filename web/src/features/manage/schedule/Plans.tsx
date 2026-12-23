import { useState } from 'react'
import { useTranslation } from 'react-i18next'
import { useQuery } from '@tanstack/react-query'
import { schedules } from '@/api/schedules'
import { Badge, Button, Empty, Loaded, Panel } from '@/components/ui'
import { isoOf } from '@/lib/dates'
import { formatDay, weekdayName } from '@/lib/format'
import { useHere } from '@/routes/here'
import type { SchedulePlan, ScheduleRule } from '@/api/gen/reservario/restaurant/v1/schedule_service_pb.js'
import { PlanSheet } from './PlanSheet'
import { Publish } from './Publish'
import { RuleSheet } from './RuleSheet'

/** The rules opening hours come from. Nothing here is live until it is published. */
export function Plans({ onPublished }: { onPublished: () => void }) {
  const { t } = useTranslation()
  const { id } = useHere()
  const plans = useQuery({ queryKey: ['schedule-plans', id], queryFn: () => schedules.plans(id) })
  const [plan, setPlan] = useState<SchedulePlan | 'new' | null>(null)
  const [rule, setRule] = useState<{ plan: SchedulePlan; rule: ScheduleRule | null } | null>(null)

  return (
    <>
      <Loaded query={plans}>
        {({ plans: all }) => (
          <>
            {all.length === 0 && (
              <Empty title={t('hours.noPlans')} hint={t('hours.noPlansHint')}>
                <Button variant="primary" onClick={() => setPlan('new')}>
                  {t('hours.firstPlan')}
                </Button>
              </Empty>
            )}
            {all.map((each) => (
              <Panel
                key={each.id?.value}
                title={each.name}
                actions={
                  <>
                    {each.status !== 'ACTIVE' && <Badge tone="warn">{t(`hours.planStatus.${each.status}`)}</Badge>}
                    <Button small onClick={() => setPlan(each)}>
                      {t('app.edit')}
                    </Button>
                    <Button small variant="primary" onClick={() => setRule({ plan: each, rule: null })}>
                      {t('hours.addRule')}
                    </Button>
                  </>
                }
              >
                <p className="dim small">
                  {[
                    each.activeFrom && t('hours.fromDay', { day: formatDay(isoOf(each.activeFrom), 'short') }),
                    each.activeTo && t('hours.toDay', { day: formatDay(isoOf(each.activeTo), 'short') }),
                    all.length > 1 && t('hours.priority', { number: each.priority }),
                  ]
                    .filter(Boolean)
                    .join(' · ')}
                </p>
                {each.rules.length === 0 ? (
                  <p className="dim flush">{t('hours.noRules')}</p>
                ) : (
                  <ul className="list">
                    {each.rules.map((one) => (
                      <li key={one.id?.value} className="row row--between row--top">
                        <Rule rule={one} />
                        <Button small onClick={() => setRule({ plan: each, rule: one })}>
                          {t('app.edit')}
                        </Button>
                      </li>
                    ))}
                  </ul>
                )}
              </Panel>
            ))}
            {all.length > 0 && (
              <div className="row">
                <Button onClick={() => setPlan('new')}>{t('hours.addPlan')}</Button>
              </div>
            )}
            {all.some((each) => each.rules.length > 0) && <Publish onPublished={onPublished} />}
          </>
        )}
      </Loaded>
      {plan && <PlanSheet plan={plan === 'new' ? null : plan} onClose={() => setPlan(null)} />}
      {rule && <RuleSheet plan={rule.plan} rule={rule.rule} onClose={() => setRule(null)} />}
    </>
  )
}

/** A rule the way somebody would say it. */
function Rule({ rule }: { rule: ScheduleRule }) {
  const { t } = useTranslation()
  return (
    <div className="grow">
      <strong>{whenOf(rule, t('hours.everyDay'))}</strong> {rule.isClosed && <Badge tone="warn">{t('today.closed')}</Badge>}
      {rule.windows.map((window) => (
        <div key={window.id?.value} className="dim">
          {window.name} {window.opensAt.slice(0, 5)}–{window.closesAt.slice(0, 5)}
          {window.crossesMidnight && ` (${t('hours.nextDay')})`}
        </div>
      ))}
      {rule.note && <div className="small dim">{rule.note}</div>}
    </div>
  )
}

function whenOf(rule: ScheduleRule, everyDay: string): string {
  switch (rule.recurrence) {
    case 'WEEKLY':
      return [0, 1, 2, 3, 4, 5, 6]
        .filter((day) => rule.weekdayMask & (1 << day))
        .map((day) => weekdayName(day))
        .join(', ')
    case 'DATE':
      return formatDay(isoOf(rule.specificDate), 'short')
    case 'DATE_RANGE':
      return `${formatDay(isoOf(rule.rangeFrom), 'short')} – ${formatDay(isoOf(rule.rangeTo), 'short')}`
    default:
      return everyDay
  }
}
