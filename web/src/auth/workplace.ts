import type { UserProfile } from '@/api/gen/reservario/identity/v1/identity_service_pb.js'
import { isStaffAt, rolesFromToken } from './permissions'

/**
 * The restaurant this account works at, if it works anywhere.
 *
 * Read from the token's scopes, so the header can decide whether to look anything up at all:
 * a guest has no workplace, and should cost no request to find that out.
 */
export function workplaceOf(profile: UserProfile | null): string | undefined {
  return profile?.scopes.find((scope) => {
    const restaurantId = scope.restaurantId?.value
    return restaurantId !== undefined && isStaffAt({ scopes: [scope] }, restaurantId)
  })?.restaurantId?.value
}

/** The first segment of the screen a shift starts on: `/sala/...` or `/uprava/...`. */
export type HomeArea = 'sala' | 'uprava'

/**
 * Where signing in should land somebody who works at [restaurantId].
 *
 * By role rather than by permission, because it has to be decided before any permission has
 * been fetched. A wrong guess costs a click and never access: the route checks for itself.
 * Null for a bartender, whose role may not read the book that the floor is drawn from.
 */
export function homeAreaOf(profile: UserProfile | null, restaurantId: string): HomeArea | null {
  const roles = rolesFromToken(profile, restaurantId)
  if (roles.includes('OWNER') || roles.includes('MANAGER')) return 'uprava'
  if (roles.includes('HOST') || roles.includes('SERVER')) return 'sala'
  return null
}
