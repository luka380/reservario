import type { ReactNode } from 'react'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { render } from '@testing-library/react'
import { MemoryRouter, useLocation } from 'react-router-dom'
import { create } from '@bufbuild/protobuf'
import '@/i18n'
import { UserProfileSchema } from '@/api/gen/reservario/identity/v1/identity_service_pb.js'
import { RestaurantSchema } from '@/api/gen/reservario/restaurant/v1/restaurant_service_pb.js'
import { decode } from '@/api/decode'
import { allows } from '@/auth/permissions'
import { useSession } from '@/auth/session'
import type { StreamState } from '@/lib/useEventStream'
import { HereContext } from '@/routes/here'
import { RESTAURANT } from './data'

/** The path the app is on, readable from a test. */
function Where() {
  return <output data-testid="path">{useLocation().pathname}</output>
}

export function renderAt(path: string, ui: ReactNode) {
  const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } })
  return render(
    <QueryClientProvider client={queryClient}>
      <MemoryRouter initialEntries={[path]}>
        {ui}
        <Where />
      </MemoryRouter>
    </QueryClientProvider>,
  )
}

export function profileOf(...scopes: { restaurantId?: string; roles: string[] }[]) {
  return create(UserProfileSchema, {
    id: { value: 'user-1' },
    displayName: 'Ana Jovanović',
    emailVerified: true,
    scopes: scopes.map(({ restaurantId, roles }) => ({
      ...(restaurantId ? { restaurantId: { value: restaurantId } } : {}),
      roles,
    })),
  })
}

export function signInAs(...scopes: Parameters<typeof profileOf>) {
  useSession.setState({ accessToken: 'token', profile: profileOf(...scopes) })
}

/** Puts a piece of a staff or management page at a restaurant, for somebody with these permissions. */
export const renderHere = (ui: ReactNode, ...permissions: string[]) => renderWhile('live', ui, ...permissions)

/** The same, with the live feed in the state given. */
export function renderWhile(live: StreamState, ui: ReactNode, ...permissions: string[]) {
  const restaurant = decode(RestaurantSchema, RESTAURANT)
  return renderAt(
    '/',
    <HereContext
      value={{
        restaurant,
        id: restaurant.id!.value,
        slug: restaurant.slug,
        timezone: restaurant.timezone,
        currency: restaurant.currency,
        can: (permission) => allows({ roles: [], permissions }, permission),
        live,
      }}
    >
      {ui}
    </HereContext>,
  )
}
