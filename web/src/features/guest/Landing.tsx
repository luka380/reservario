import { useState } from 'react'
import { Link } from 'react-router-dom'
import { useTranslation } from 'react-i18next'
import { useQuery } from '@tanstack/react-query'
import { restaurants } from '@/api/endpoints'
import { ErrorNotice, Panel, Spinner, inputStyle } from '@/components/ui'

export default function Landing() {
  const { t } = useTranslation()
  const [query, setQuery] = useState('')

  const { data, isPending, error } = useQuery({
    queryKey: ['restaurants', query],
    queryFn: () => restaurants.list(query || undefined),
  })

  return (
    <div style={{ maxWidth: 880, margin: '0 auto', padding: 'var(--sp-5)' }}>
      <h1 style={{ fontSize: 'var(--fs-xl)', marginBottom: 'var(--sp-2)' }}>{t('landing.title')}</h1>
      <p style={{ color: 'var(--c-text-dim)', marginTop: 0 }}>{t('landing.subtitle')}</p>

      <label>
        <span className="sr-only">{t('app.search')}</span>
        <input
          type="search"
          placeholder={t('landing.searchPlaceholder')}
          value={query}
          onChange={(e) => setQuery(e.target.value)}
          style={{ ...inputStyle, marginBottom: 'var(--sp-5)' }}
        />
      </label>

      {isPending && <Spinner />}
      {error != null && <ErrorNotice error={error} />}

      <div style={{ display: 'grid', gap: 'var(--sp-3)', gridTemplateColumns: 'repeat(auto-fill, minmax(260px, 1fr))' }}>
        {data?.restaurants.map((restaurant) => (
          <Link key={restaurant.id?.value} to={`/r/${restaurant.slug}`} style={{ textDecoration: 'none', color: 'inherit' }}>
            <Panel>
              <h2 style={{ margin: 0, fontSize: 'var(--fs-lg)' }}>{restaurant.name}</h2>
              <p style={{ color: 'var(--c-text-dim)', margin: 'var(--sp-1) 0 0' }}>{restaurant.city}</p>
              {restaurant.description && (
                <p style={{ margin: 'var(--sp-2) 0 0' }}>{restaurant.description}</p>
              )}
            </Panel>
          </Link>
        ))}
      </div>

      {data?.restaurants.length === 0 && (
        <p style={{ color: 'var(--c-text-dim)' }}>{t('landing.noResults')}</p>
      )}
    </div>
  )
}
