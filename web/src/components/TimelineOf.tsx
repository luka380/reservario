import { useTranslation } from 'react-i18next'
import { useQuery } from '@tanstack/react-query'
import { timeline, type StreamType } from '@/api/history'
import { language } from '@/i18n'
import { instantOf } from '@/lib/dates'
import { formatDateTime } from '@/lib/format'
import type { TimelineEntry } from '@/api/gen/reservario/timeline/v1/timeline_service_pb.js'
import { Loaded } from './ui'

/** What has happened to one thing, folded away until somebody asks. */
export function TimelineOf({
  restaurantId,
  streamType,
  streamId,
  timezone,
}: {
  restaurantId: string
  streamType: StreamType
  streamId: string
  timezone: string
}) {
  const { t } = useTranslation()
  const history = useQuery({
    queryKey: ['timeline', restaurantId, streamType, streamId],
    queryFn: () => timeline.of(restaurantId, streamType, streamId),
  })
  return (
    <details>
      <summary>{t('history.title')}</summary>
      <Loaded query={history}>
        {({ entries }) => (entries.length === 0 ? <p className="dim">{t('history.empty')}</p> : <Entries entries={entries} timezone={timezone} />)}
      </Loaded>
    </details>
  )
}

export function Entries({ entries, timezone }: { entries: TimelineEntry[]; timezone: string }) {
  const { t } = useTranslation()
  return (
    <ul className="list list--tight">
      {entries.map((entry) => (
        <li key={entry.id?.value}>
          <div>{language() === 'en' && entry.summaryEn ? entry.summaryEn : entry.summary}</div>
          <div className="small dim">
            {formatDateTime(instantOf(entry.occurredAt), timezone)} · {entry.actor?.displayName || t('history.system')}
          </div>
        </li>
      ))}
    </ul>
  )
}
