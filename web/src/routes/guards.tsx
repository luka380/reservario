import type { ReactNode } from 'react'
import { Navigate, useParams } from 'react-router-dom'
import { useTranslation } from 'react-i18next'
import { useQuery } from '@tanstack/react-query'
import { restaurants } from '@/api/endpoints'
import { usePermissions } from '@/auth/permissions'
import { useSession } from '@/auth/session'
import { ErrorNotice, Spinner } from '@/components/ui'

/**
 * Resolves the restaurant a staff or manager route is about.
 *
 * The URL carries a slug because that is what a person can read and share; everything
 * downstream needs the id. One lookup, cached, and every child gets both.
 */
export function useRestaurantFromRoute() {
  const { slug = '' } = useParams()
  return useQuery({
    queryKey: ['restaurant', slug],
    enabled: slug.length > 0,
    staleTime: 5 * 60 * 1000,
    queryFn: () => restaurants.get(slug),
  })
}

export function RequireSignIn({ children }: { children: ReactNode }) {
  const restored = useSession((s) => s.restored)
  const signedIn = useSession((s) => s.accessToken !== null)

  // Waiting for the cookie refresh to settle, rather than bouncing a signed-in user to the
  // login screen for the half-second before their session comes back.
  if (!restored) return <Spinner />
  if (!signedIn) return <Navigate to="/prijava" replace state={{ from: location.pathname }} />
  return <>{children}</>
}

/**
 * Renders the route only if the caller holds [permission] at the restaurant in the path.
 *
 * The same account can be a server at one restaurant and a manager at another, so the
 * question is never "may this person do X" but "may this person do X *here*". The server
 * asks it again on every call; this gate exists so a person is not shown a screen that
 * will only refuse them.
 */
export function RequirePermission({
  permission,
  children,
}: {
  permission: string
  children: ReactNode
}) {
  const { t } = useTranslation()
  const restaurant = useRestaurantFromRoute()
  const { data: grant, isPending, error } = usePermissions(restaurant.data?.id?.value)

  if (restaurant.isPending || isPending) return <Spinner />
  if (restaurant.error) return <ErrorNotice error={restaurant.error} />
  if (error) return <ErrorNotice error={error} />

  if (!grant?.permissions.includes(permission)) {
    // Named rather than blank: someone sent here by a shared link should learn what they
    // would need, not stare at an empty page wondering whether the app is broken.
    return (
      <div role="alert" style={{ padding: 'var(--sp-5)', maxWidth: 480 }}>
        <h1 style={{ fontSize: 'var(--fs-lg)', margin: 0 }}>{t('errors.PERMISSION_DENIED')}</h1>
        <p style={{ color: 'var(--c-text-dim)' }}>
          {t('errors.needsPermission', { permission })}
        </p>
      </div>
    )
  }
  return <>{children}</>
}
