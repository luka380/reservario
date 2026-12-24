import { useEffect, useMemo, useRef, type ReactNode } from 'react'
import { NavLink, Navigate, Outlet, useLocation, useParams } from 'react-router-dom'
import { useTranslation } from 'react-i18next'
import { useQuery } from '@tanstack/react-query'
import { restaurants } from '@/api/restaurants'
import { allows, allowsAt, useGrant } from '@/auth/permissions'
import { useSession } from '@/auth/session'
import { ErrorNotice, Page, Spinner } from '@/components/ui'
import { useEventStream } from '@/lib/useEventStream'
import { Closed } from './Closed'
import { HereContext, useHere, type Here } from './here'

export function RequireSignIn({ children }: { children: ReactNode }) {
  const signedIn = useSession((s) => s.accessToken !== null)
  const { pathname, search } = useLocation()
  if (!signedIn) return <Navigate to="/prijava" replace state={{ from: pathname + search }} />
  return <>{children}</>
}

type Area = 'sala' | 'uprava'

/** Each area's pages and the permission each one needs. The routes ask for the same ones. */
export const PAGES = {
  floor: { area: 'sala', path: '', permission: 'reservation:read' },
  bookings: { area: 'sala', path: 'rezervacije', permission: 'reservation:read' },
  guests: { area: 'sala', path: 'gosti', permission: 'reservation:read' },
  receipts: { area: 'sala', path: 'racuni', permission: 'receipt:issue' },
  today: { area: 'sala', path: 'danas', permission: 'schedule:write:today' },
  overview: { area: 'uprava', path: '', permission: 'staff:read' },
  schedule: { area: 'uprava', path: 'raspored', permission: 'schedule:write:template' },
  floorPlan: { area: 'uprava', path: 'sala', permission: 'floorplan:manage' },
  menu: { area: 'uprava', path: 'jelovnik', permission: 'menu:manage' },
  staff: { area: 'uprava', path: 'osoblje', permission: 'staff:read' },
  history: { area: 'uprava', path: 'istorija', permission: 'timeline:read' },
  settings: { area: 'uprava', path: 'podesavanja', permission: 'restaurant:write' },
} as const satisfies Record<string, { area: Area; path: string; permission: string }>

export type PageKey = keyof typeof PAGES

/** Finds the restaurant in the address and what the person may do there, once for every page under it. */
export function Workplace({ area }: { area: Area }) {
  const { slug = '' } = useParams()
  const restaurant = useQuery({
    queryKey: ['restaurant', slug],
    staleTime: 60_000,
    queryFn: () => restaurants.get(slug),
  })
  const id = restaurant.data?.id?.value
  const grant = useGrant(id)
  const mayWatch = allows(grant.data, 'reservation:read')
  const live = useEventStream(mayWatch ? id : undefined)

  const here = useMemo<Here | null>(() => {
    if (!restaurant.data || !id || !grant.data) return null
    return {
      restaurant: restaurant.data,
      id,
      slug: restaurant.data.slug,
      timezone: restaurant.data.timezone,
      currency: restaurant.data.currency,
      can: (permission) => allowsAt(restaurant.data.status, grant.data, permission),
      live,
    }
  }, [restaurant.data, id, grant.data, live])

  if (here) {
    return (
      <HereContext value={here}>
        <AreaTabs area={area} />
        <Outlet />
      </HereContext>
    )
  }
  const error = restaurant.error ?? grant.error
  if (error) {
    return (
      <Page>
        <ErrorNotice error={error} onRetry={() => void (restaurant.error ? restaurant.refetch() : grant.refetch())} />
      </Page>
    )
  }
  return <Spinner />
}

function AreaTabs({ area }: { area: Area }) {
  const { t } = useTranslation()
  const { slug, can } = useHere()
  const pages = (Object.entries(PAGES) as [PageKey, (typeof PAGES)[PageKey]][]).filter(
    ([, page]) => page.area === area && can(page.permission),
  )
  const { pathname } = useLocation()
  const tabs = useRef<HTMLElement>(null)
  // On a phone the tabs do not all fit, and the one that is open should be among those that show.
  useEffect(() => {
    void tabs.current?.querySelector('[aria-current]')?.scrollIntoView({ block: 'nearest', inline: 'center' })
  }, [pathname])
  if (pages.length < 2) return null
  return (
    <nav ref={tabs} className="tabs" aria-label={t(`nav.${area}`)}>
      {pages.map(([key, page]) => (
        <NavLink key={key} to={`/${area}/${slug}${page.path && `/${page.path}`}`} end>
          {t(`pages.${key}`)}
        </NavLink>
      ))}
    </nav>
  )
}

/** Says who can help, rather than showing a page that will only refuse. */
export function Needs({ permission, children }: { permission: string; children: ReactNode }) {
  const { t } = useTranslation()
  const { can, restaurant } = useHere()
  if (can(permission)) return <>{children}</>
  if (restaurant.status === 'RETIRED') {
    return (
      <Page width="narrow">
        <Closed />
      </Page>
    )
  }
  return (
    <Page width="narrow">
      <div role="alert" className="notice notice--warn">
        <strong>{t('errors.PERMISSION_DENIED')}</strong>
        <p>{t('errors.askManager')}</p>
      </div>
    </Page>
  )
}
