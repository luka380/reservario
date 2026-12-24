import type { UserProfile } from '@/api/gen/reservario/identity/v1/identity_service_pb.js'
import { rolesAt } from './permissions'

const STAFF_ROLES = ['SERVER', 'HOST', 'BARTENDER', 'MANAGER', 'OWNER']

/** Where this account works, going by the token alone. A guest costs no request to find out. */
export const worksSomewhere = (profile: UserProfile | null): boolean =>
  profile?.scopes.some((scope) => scope.roles.some((role) => STAFF_ROLES.includes(role) || role === 'ADMIN')) ?? false

/** The restaurant nobody has to be asked about: the only one, or the only one that has not closed for good. */
export function onlyOne<T extends { status: string }>(list: T[]): T | undefined {
  const inUse = list.filter((restaurant) => restaurant.status !== 'RETIRED')
  return inUse.length === 1 ? inUse[0] : list.length === 1 ? list[0] : undefined
}

/**
 * The first page of a shift at a restaurant: management for those who run it, the floor for
 * everybody else. The page checks for itself, so a wrong guess costs a click.
 */
export function homeAt(profile: UserProfile | null, restaurant: { id?: { value: string }; slug: string }): string {
  const runsIt = rolesAt(profile, restaurant.id?.value).some((role) => ['OWNER', 'MANAGER', 'ADMIN'].includes(role))
  return `/${runsIt ? 'uprava' : 'sala'}/${restaurant.slug}`
}
