import { useParams } from 'react-router-dom'
import { useTranslation } from 'react-i18next'
import { useQuery } from '@tanstack/react-query'
import { menus } from '@/api/menu'
import { restaurants } from '@/api/restaurants'
import { schedules } from '@/api/schedules'
import { Photo } from '@/components/Photo'
import { Badge, ButtonLink, Loaded, Page, Panel } from '@/components/ui'
import { addDays, instantOf, isoOf, msOf, todayIn } from '@/lib/dates'
import { formatDay, formatMoney, formatTime } from '@/lib/format'
import type { Restaurant } from '@/api/gen/reservario/restaurant/v1/restaurant_service_pb.js'

export default function RestaurantPage() {
  const { slug = '' } = useParams()
  const restaurant = useQuery({ queryKey: ['restaurant', slug], queryFn: () => restaurants.get(slug) })
  return (
    <Page>
      <Loaded query={restaurant}>{(place) => <Place place={place} />}</Loaded>
    </Page>
  )
}

function Place({ place }: { place: Restaurant }) {
  const { t } = useTranslation()
  const id = place.id!.value
  const photos = useQuery({ queryKey: ['photos', id], queryFn: () => restaurants.photos(id) })
  const [cover, ...more] = photos.data?.photos ?? []

  return (
    <>
      {cover && <Photo cover restaurantId={id} photoId={cover.id!.value} caption={cover.caption || place.name} />}
      <header className="page__head">
        <div>
          <h1>{place.name}</h1>
          <p>{[place.addressLine, place.city].filter(Boolean).join(', ')}</p>
        </div>
        {place.status === 'ACTIVE' ? (
          <ButtonLink variant="primary" to={`/r/${place.slug}/rezervacija`}>
            {t('restaurant.book')}
          </ButtonLink>
        ) : (
          <Badge tone="warn">{t('restaurant.notPublic')}</Badge>
        )}
      </header>
      {place.description && <p className="preline flush">{place.description}</p>}
      {more.length > 0 && (
        <div className="gallery">
          {more.map((photo) => (
            <Photo key={photo.id?.value} restaurantId={id} photoId={photo.id!.value} caption={photo.caption} />
          ))}
        </div>
      )}
      <div className="split split--even">
        <Panel title={t('restaurant.hours')}>
          <Hours id={id} timezone={place.timezone} />
        </Panel>
        <Panel title={t('restaurant.contact')}>
          <dl className="facts">
            {place.phone && (
              <>
                <dt>{t('restaurant.phone')}</dt>
                <dd>
                  <a href={`tel:${place.phone}`}>{place.phone}</a>
                </dd>
              </>
            )}
            {place.email && (
              <>
                <dt>{t('restaurant.email')}</dt>
                <dd>
                  <a href={`mailto:${place.email}`}>{place.email}</a>
                </dd>
              </>
            )}
            {place.addressLine && (
              <>
                <dt>{t('restaurant.address')}</dt>
                <dd>{[place.addressLine, place.city].filter(Boolean).join(', ')}</dd>
              </>
            )}
          </dl>
          {!place.phone && !place.email && !place.addressLine && <p className="dim flush">{t('restaurant.noContact')}</p>}
        </Panel>
      </div>
      <Panel title={t('restaurant.menu')}>
        <MenuList id={id} />
      </Panel>
    </>
  )
}

/** The coming week, which answers "are you open on Sunday" where today's hours alone would not. */
function Hours({ id, timezone }: { id: string; timezone: string }) {
  const { t } = useTranslation()
  const today = todayIn(timezone)
  const week = useQuery({
    queryKey: ['days', id, today, 'week'],
    queryFn: () => schedules.days(id, today, addDays(today, 6)),
  })
  return (
    <Loaded query={week}>
      {({ days }) =>
        days.length === 0 ? (
          <p className="dim flush">{t('restaurant.noHours')}</p>
        ) : (
          <dl className="facts">
            {days.map((day) => (
              <div key={isoOf(day.date)} className="facts__row">
                <dt>{formatDay(isoOf(day.date), 'short')}</dt>
                <dd>
                  {day.status === 'CLOSED' ? (
                    <span className="dim">{t('restaurant.closed')}</span>
                  ) : (
                    day.windows.map((window) => (
                      <div key={msOf(window.opensAt)}>
                        {window.name} {formatTime(instantOf(window.opensAt), timezone)}–{formatTime(instantOf(window.closesAt), timezone)}
                      </div>
                    ))
                  )}
                </dd>
              </div>
            ))}
          </dl>
        )
      }
    </Loaded>
  )
}

function MenuList({ id }: { id: string }) {
  const { t } = useTranslation()
  const menu = useQuery({ queryKey: ['menu', id], queryFn: () => menus.get(id) })
  return (
    <Loaded query={menu}>
      {({ sections }) => {
        const served = sections.filter((section) => section.items.length > 0)
        if (served.length === 0) return <p className="dim flush">{t('restaurant.noMenu')}</p>
        return (
          <div className="stack">
            {served.map((section) => (
              <section key={section.id?.value}>
                <h3>{section.name}</h3>
                <ul className="list list--tight">
                  {section.items.map((item) => (
                    <li key={item.id?.value} className="row row--between row--nowrap row--top">
                      <div>
                        {item.name}
                        {item.description && <div className="small dim">{item.description}</div>}
                        {item.allergens.length > 0 && (
                          <div className="small dim">
                            {t('restaurant.allergens')}: {item.allergens.join(', ')}
                          </div>
                        )}
                      </div>
                      <span className="num">{formatMoney(item.price)}</span>
                    </li>
                  ))}
                </ul>
              </section>
            ))}
          </div>
        )
      }}
    </Loaded>
  )
}
