import type { ReactNode } from 'react'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { render } from '@testing-library/react'
import { MemoryRouter, useLocation } from 'react-router-dom'
import { create } from '@bufbuild/protobuf'
import '@/i18n'
import { UserProfileSchema } from '@/api/gen/reservario/identity/v1/identity_service_pb.js'
import { useSession } from '@/auth/session'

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
    scopes: scopes.map(({ restaurantId, roles }) => ({
      ...(restaurantId ? { restaurantId: { value: restaurantId } } : {}),
      roles,
    })),
  })
}

export function signInAs(...scopes: Parameters<typeof profileOf>) {
  useSession.setState({ accessToken: 'token', profile: profileOf(...scopes), restored: true })
}
