import { Link, Navigate, useLocation } from 'react-router-dom'
import { useTranslation } from 'react-i18next'
import { useQuery } from '@tanstack/react-query'
import { restaurants } from '@/api/restaurants'
import { rolesAt } from '@/auth/permissions'
import { useSession } from '@/auth/session'
import { homeAt, onlyOne } from '@/auth/workplace'
import { Badge, ButtonLink, Empty, Loaded, Page } from '@/components/ui'

/**
 * Every restaurant this account has something to do at. Also what `/sala` and `/uprava` lead
 * to without a restaurant, and then somebody who has only one goes straight there.
 */
export default function MyRestaurants() {
  const { t } = useTranslation()
  const { pathname } = useLocation()
  const area = pathname === '/moji-restorani' ? null : pathname
  const profile = useSession((s) => s.profile)
  const mine = useQuery({ queryKey: ['my-restaurants', profile?.id?.value], queryFn: restaurants.mine })

  return (
    <Page
      title={t('nav.myRestaurants')}
      actions={
        <ButtonLink to="/novi-restoran" variant="primary">
          {t('work.addRestaurant')}
        </ButtonLink>
      }
    >
      <Loaded query={mine}>
        {({ restaurants: list }) => {
          const only = area && onlyOne(list)
          if (only) return <Navigate to={`${area}/${only.slug}`} replace />
          if (list.length === 0) return <Empty title={t('work.none')} hint={t('work.noneHint')} />
          return (
            <ul className="cards plain">
              {list.map((restaurant) => (
                <li key={restaurant.id?.value}>
                  <Link className="panel stack" to={area ? `${area}/${restaurant.slug}` : homeAt(profile, restaurant)}>
                    <h2 className="flush large">{restaurant.name}</h2>
                    <p className="dim flush">{restaurant.city}</p>
                    <div className="row">
                      {restaurant.status !== 'ACTIVE' && <Badge tone="warn">{t(`settings.status.${restaurant.status}`)}</Badge>}
                      {rolesAt(profile, restaurant.id?.value)
                        .filter((role) => role !== 'CUSTOMER')
                        .map((role) => (
                          <Badge key={role}>{t(`staff.role.${role}`)}</Badge>
                        ))}
                    </div>
                  </Link>
                </li>
              ))}
            </ul>
          )
        }}
      </Loaded>
    </Page>
  )
}
