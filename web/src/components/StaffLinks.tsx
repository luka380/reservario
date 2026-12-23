import { NavLink, matchPath, useLocation } from 'react-router-dom'
import { useTranslation } from 'react-i18next'
import { useQuery } from '@tanstack/react-query'
import { restaurants } from '@/api/endpoints'
import { usePermissions } from '@/auth/permissions'
import { useSession } from '@/auth/session'
import { workplaceOf } from '@/auth/workplace'

/** Holding any of these means there is something on the management page to manage. */
const MANAGEMENT = ['schedule:write:template', 'floorplan:manage', 'staff:read', 'menu:manage', 'timeline:read']

/**
 * The way into the staff screens, for the people who work there.
 *
 * Shown by the same permissions the routes check, so a link never leads to a refusal. The
 * restaurant is the one in the address when there is one — somebody who works at two is
 * looking at one of them — and otherwise the one their role is held at.
 */
export function StaffLinks() {
  const { t } = useTranslation()
  const { pathname } = useLocation()
  const workplace = useSession((s) => workplaceOf(s.profile))
  const inAddress = ['/sala/:slug/*', '/uprava/:slug/*']
    .map((pattern) => matchPath(pattern, pathname)?.params.slug)
    .find(Boolean)
  const idOrSlug = inAddress ?? workplace

  const restaurant = useQuery({
    queryKey: ['restaurant', idOrSlug],
    enabled: workplace !== undefined && idOrSlug !== undefined,
    staleTime: 5 * 60 * 1000,
    queryFn: () => restaurants.get(idOrSlug!),
  })
  const restaurantId = restaurant.data?.id?.value
  const { data: grant } = usePermissions(restaurantId)

  if (!restaurant.data || !restaurantId || !grant) return null

  const { slug } = restaurant.data
  const can = (permission: string) => grant.permissions.includes(permission)
  const links: [string, string, boolean][] = [
    [`/sala/${slug}`, t('nav.staff'), can('reservation:read')],
    [`/sala/${slug}/danas`, t('nav.today'), can('schedule:write:today')],
    [`/uprava/${slug}`, t('nav.manage'), MANAGEMENT.some(can)],
  ]

  return links
    .filter(([, , allowed]) => allowed)
    .map(([to, label]) => (
      <NavLink
        key={to}
        to={to}
        end
        style={({ isActive }) => ({
          color: isActive ? 'var(--c-text)' : 'var(--c-text-dim)',
          fontWeight: isActive ? 600 : undefined,
        })}
      >
        {label}
      </NavLink>
    ))
}
