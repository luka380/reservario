import { useState } from 'react'
import { useParams } from 'react-router-dom'
import { useTranslation } from 'react-i18next'
import { useQuery } from '@tanstack/react-query'
import { restaurants, timeline } from '@/api/endpoints'
import { formatDateTime, instantOf } from '@/lib/format'
import { ErrorNotice, Panel, Spinner, inputStyle } from '@/components/ui'

/**
 * The append-only history.
 *
 * Rows render from the summary the timeline service wrote at the time, not from a lookup
 * now. That is why an entry about a table retired last winter still reads correctly — the
 * name it needs was copied into the record, so nothing here can dangle.
 */
export default function TimelineView() {
  const { slug = '' } = useParams()
  const { t } = useTranslation()
  const [text, setText] = useState('')
  const [eventType, setEventType] = useState('')

  const restaurant = useQuery({ queryKey: ['restaurant', slug], queryFn: () => restaurants.get(slug) })
  const restaurantId = restaurant.data?.id?.value
  const timezone = restaurant.data?.timezone ?? 'Europe/Belgrade'
  const filtering = text.length > 0 || eventType.length > 0

  const page = useQuery({
    queryKey: ['timeline', restaurantId, text, eventType],
    enabled: Boolean(restaurantId),
    queryFn: () =>
      filtering
        ? timeline.search(restaurantId!, { text: text || undefined, eventType: eventType || undefined })
        : timeline.restaurant(restaurantId!, {}),
  })

  if (restaurant.isPending) return <Spinner />
  if (restaurant.error) return <ErrorNotice error={restaurant.error} />

  return (
    <div style={{ maxWidth: 860, margin: '0 auto', padding: 'var(--sp-4)', display: 'grid', gap: 'var(--sp-3)' }}>
      <div style={{ display: 'flex', gap: 'var(--sp-3)', flexWrap: 'wrap' }}>
        <input
          type="search"
          placeholder={t('timeline.filterText')}
          value={text}
          onChange={(e) => setText(e.target.value)}
          style={{ ...inputStyle, maxWidth: 320 }}
        />
        <input
          placeholder={t('timeline.filterType')}
          value={eventType}
          onChange={(e) => setEventType(e.target.value)}
          style={{ ...inputStyle, maxWidth: 260 }}
        />
      </div>

      {page.isPending && <Spinner />}
      {page.error != null && <ErrorNotice error={page.error} />}
      {page.data?.entries.length === 0 && <p style={{ color: 'var(--c-text-dim)' }}>{t('timeline.empty')}</p>}

      {page.data?.entries.map((entry) => (
        <Panel key={entry.id?.value}>
          <div style={{ display: 'flex', gap: 'var(--sp-3)', alignItems: 'baseline' }}>
            <time style={{ color: 'var(--c-text-dim)', fontSize: 'var(--fs-sm)', whiteSpace: 'nowrap' }}>
              {formatDateTime(instantOf(entry.occurredAt), timezone)}
            </time>
            <span style={{ flex: 1 }}>{entry.summary}</span>
            <code style={{ color: 'var(--c-text-dim)', fontSize: 'var(--fs-sm)' }}>{entry.eventType}</code>
          </div>
        </Panel>
      ))}
    </div>
  )
}
