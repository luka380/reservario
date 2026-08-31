import { Link, useParams } from 'react-router-dom'
import { useTranslation } from 'react-i18next'
import { useQuery } from '@tanstack/react-query'
import { menu as menuApi, restaurants, schedules } from '@/api/endpoints'
import { formatMoney, formatTime, instantOf, isoToday } from '@/lib/format'
import { Button, ErrorNotice, Panel, Spinner } from '@/components/ui'

export default function RestaurantPage() {
  const { slug = '' } = useParams()
  const { t } = useTranslation()

  const restaurant = useQuery({ queryKey: ['restaurant', slug], queryFn: () => restaurants.get(slug) })
  const id = restaurant.data?.id?.value

  const today = useQuery({
    queryKey: ['days', id, isoToday()],
    enabled: Boolean(id),
    queryFn: () => schedules.day(id!, isoToday()),
  })

  const menu = useQuery({
    queryKey: ['menu', id],
    enabled: Boolean(id),
    queryFn: () => menuApi.get(id!),
  })

  if (restaurant.isPending) return <Spinner />
  if (restaurant.error) return <ErrorNotice error={restaurant.error} />
  const place = restaurant.data!

  return (
    <div style={{ maxWidth: 880, margin: '0 auto', padding: 'var(--sp-5)', display: 'grid', gap: 'var(--sp-4)' }}>
      <header>
        <h1 style={{ fontSize: 'var(--fs-xl)', margin: 0 }}>{place.name}</h1>
        <p style={{ color: 'var(--c-text-dim)' }}>
          {place.addressLine}
          {place.addressLine && place.city ? ', ' : ''}
          {place.city}
        </p>
        <Link to={`/r/${slug}/rezervacija`}>
          <Button variant="primary">{t('restaurant.book')}</Button>
        </Link>
      </header>

      <Panel title={t('restaurant.hours')}>
        {today.isPending && <Spinner />}
        {today.data?.status === 'CLOSED' && <p>{t('restaurant.closed')}</p>}
        {today.data?.windows.map((window) => (
          <p key={window.id?.value} style={{ margin: 'var(--sp-1) 0' }}>
            <strong>{window.name}</strong> · {formatTime(instantOf(window.opensAt), place.timezone)}–
            {formatTime(instantOf(window.closesAt), place.timezone)}
          </p>
        ))}
      </Panel>

      <Panel title={t('restaurant.menu')}>
        {menu.isPending && <Spinner />}
        {menu.data?.sections.map((section) => (
          <div key={section.id?.value} style={{ marginBottom: 'var(--sp-4)' }}>
            <h3 style={{ fontSize: 'var(--fs-base)', marginBottom: 'var(--sp-2)' }}>{section.name}</h3>
            {section.items.map((item) => (
              <div
                key={item.id?.value}
                style={{ display: 'flex', justifyContent: 'space-between', gap: 'var(--sp-3)', padding: 'var(--sp-1) 0' }}
              >
                <span>
                  {item.name}
                  {item.description && (
                    <span style={{ color: 'var(--c-text-dim)' }}> — {item.description}</span>
                  )}
                </span>
                <span style={{ whiteSpace: 'nowrap' }}>{formatMoney(item.price)}</span>
              </div>
            ))}
          </div>
        ))}
        {menu.data && menu.data.sections.length === 0 && <p>{t('app.none')}</p>}
      </Panel>
    </div>
  )
}
