import { useTranslation } from 'react-i18next'
import { schedules } from '@/api/schedules'
import { Button, ErrorNotice, Loaded, Panel } from '@/components/ui'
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
