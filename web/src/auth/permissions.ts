import { useQuery } from '@tanstack/react-query'
import { http } from '@/api/client'
import { useSession } from './session'
import type { UserProfile } from '@/api/gen/reservario/identity/v1/identity_service_pb.js'

/**
 * What the signed-in person may do at one restaurant, as the server works it out from the
 * roles in their token. It decides which buttons are offered; the services decide what happens.
 */
export interface Grant {
  roles: string[]
  permissions: string[]
}

/** An owner's grant is `*`, which stands for every permission there is. */
export const allows = (grant: Grant | undefined, permission: string): boolean =>
  grant?.permissions.some((held) => held === '*' || held === permission) ?? false

/** What nobody can do any more at a restaurant that has closed for good. Paying and reading go on. */
const OVER_WHEN_CLOSED = new Set([
  'restaurant:write',
  'floorplan:manage',
  'table:manage',
  'schedule:write:template',
  'schedule:write:today',
  'schedule:override:future',
  'shift:manage',
  'assignment:manage',
  'menu:manage',
  'price:manage',
  'reservation:create',
  'reservation:modify',
  'reservation:assign',
])

export const allowsAt = (status: string, grant: Grant | undefined, permission: string): boolean =>
  !(status === 'RETIRED' && OVER_WHEN_CLOSED.has(permission)) && allows(grant, permission)

/** The roles in the token at [restaurantId], including those that hold everywhere. */
export function rolesAt(profile: Pick<UserProfile, 'scopes'> | null, restaurantId: string | undefined): string[] {
  if (!profile) return []
  return profile.scopes
    .filter((scope) => !scope.restaurantId || scope.restaurantId.value === restaurantId)
    .flatMap((scope) => scope.roles)
}

export function useGrant(restaurantId: string | undefined) {
  const profile = useSession((s) => s.profile)
  const signedIn = useSession((s) => s.accessToken !== null)
  // The roles and the catalogue's version are part of the key, so a token that carries
  // different ones asks again by itself.
  const roles = rolesAt(profile, restaurantId).sort().join()

  return useQuery({
    queryKey: ['permissions', restaurantId, profile?.id?.value, profile?.permVersion, roles],
    enabled: signedIn && restaurantId !== undefined,
    staleTime: 5 * 60 * 1000,
    queryFn: async () => (await http.get<Grant>('/me/permissions', { params: { restaurantId } })).data,
  })
}
