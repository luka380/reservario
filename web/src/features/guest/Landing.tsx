import { useDeferredValue, useState } from 'react'
import { Link } from 'react-router-dom'
import { useTranslation } from 'react-i18next'
import { keepPreviousData, useQuery } from '@tanstack/react-query'
import { restaurants } from '@/api/restaurants'
import { useSession } from '@/auth/session'
import { Photo } from '@/components/Photo'
import { ButtonLink, Empty, Field, Loaded, Page } from '@/components/ui'
import type { Restaurant } from '@/api/gen/reservario/restaurant/v1/restaurant_service_pb.js'

export default function Landing() {
  const { t } = useTranslation()
  const [typed, setTyped] = useState('')
  const query = useDeferredValue(typed.trim())
  const signedIn = useSession((s) => s.accessToken !== null)
  const found = useQuery({
    queryKey: ['restaurants', query],
    placeholderData: keepPreviousData,
    queryFn: () => restaurants.search(query),
  })

  return (
    <Page title={t('landing.title')} subtitle={t('landing.subtitle')}>
      <Field label={t('landing.search')}>
        <input className="input" type="search" placeholder={t('landing.searchHint')} value={typed} onChange={(e) => setTyped(e.target.value)} />
      </Field>
      <Loaded query={found}>
        {(page) =>
          page.restaurants.length === 0 ? (
            <Empty title={t(query ? 'landing.noResults' : 'landing.noRestaurants')} />
          ) : (
            <ul className="cards plain">
              {page.restaurants.map((restaurant) => (
                <li key={restaurant.id?.value}>
                  <Card restaurant={restaurant} />
                </li>
              ))}
            </ul>
          )
        }
      </Loaded>
      <p className="dim">
        {t('landing.ownRestaurant')}{' '}
        <ButtonLink variant="quiet" to={signedIn ? '/novi-restoran' : '/registracija'} state={{ from: '/novi-restoran' }}>
          {t('landing.addRestaurant')}
        </ButtonLink>
      </p>
    </Page>
  )
}

function Card({ restaurant }: { restaurant: Restaurant }) {
  const id = restaurant.id!.value
  const photos = useQuery({ queryKey: ['photos', id], staleTime: 60_000, queryFn: () => restaurants.photos(id) })
  const cover = photos.data?.photos[0]
  return (
    <Link className="panel stack" to={`/r/${restaurant.slug}`}>
      {cover && <Photo restaurantId={id} photoId={cover.id!.value} caption={cover.caption || restaurant.name} />}
      <h2 className="flush large">{restaurant.name}</h2>
      <p className="dim flush">{restaurant.city}</p>
      {restaurant.description && <p className="flush">{restaurant.description}</p>}
    </Link>
  )
}
