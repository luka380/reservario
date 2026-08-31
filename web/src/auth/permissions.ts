import { useQuery } from '@tanstack/react-query'
import { http } from '@/api/client'
import { useSession } from './session'

/**
 * What the signed-in person may do at one restaurant.
 *
 * Resolved by the server rather than by mapping roles to permissions here — the catalogue
 * lives in identity-service and changes without a deploy, and a second copy in the client
 * would be a second answer to the same question. This decides which buttons exist; the
 * gateway and the service decide what actually happens, which is why hiding a button is a
 * courtesy and never a control.
 */
export interface Grant {
  restaurantId: string
  roles: string[]
  permissions: string[]
}

export function permissionsQueryKey(restaurantId: string | undefined, permVersion: number) {
  return ['permissions', restaurantId ?? 'global', permVersion] as const
}

export function usePermissions(restaurantId: string | undefined) {
  const profile = useSession((s) => s.profile)
  const signedIn = useSession((s) => s.accessToken !== null)

  return useQuery({
    // perm_ver is part of the key, so a catalogue change invalidates the cache by itself
    // rather than waiting for a stale-time to lapse.
    queryKey: permissionsQueryKey(restaurantId, profile?.permVersion ?? 0),
    enabled: signedIn,
    staleTime: 5 * 60 * 1000,
    queryFn: async (): Promise<Grant> => {
      const { data } = await http.get<Grant>('/me/permissions', {
        params: restaurantId ? { restaurantId } : {},
      })
      return data
    },
  })
}

/** True when the caller holds [permission] at [restaurantId]. */
export function useCan(permission: string, restaurantId: string | undefined): boolean {
  const { data } = usePermissions(restaurantId)
  return data?.permissions.includes(permission) ?? false
}

/** The roles the token itself carries, for a menu that must render before any request. */
export function rolesFromToken(
  profile: { scopes: { restaurantId?: { value: string }; roles: string[] }[] } | null,
  restaurantId: string | undefined,
): string[] {
  if (!profile) return []
  return profile.scopes
    .filter((scope) => {
      const scoped = scope.restaurantId?.value
      return !scoped || scoped === restaurantId
    })
    .flatMap((scope) => scope.roles)
}

/** Does this account work at this restaurant at all — beyond being a customer of it? */
export function isStaffAt(
  profile: Parameters<typeof rolesFromToken>[0],
  restaurantId: string | undefined,
): boolean {
  const staffRoles = ['SERVER', 'HOST', 'BARTENDER', 'MANAGER', 'OWNER', 'ADMIN']
  return rolesFromToken(profile, restaurantId).some((role) => staffRoles.includes(role))
}
