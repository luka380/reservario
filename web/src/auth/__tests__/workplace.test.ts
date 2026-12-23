import { describe, expect, it } from 'vitest'
import { allows, rolesAt } from '../permissions'
import { homeAt, worksSomewhere } from '../workplace'
import { profileOf } from '@/test/render'

const PLACE = { id: { value: 'r' }, slug: 'tri-sesira' }

describe('who works somewhere', () => {
  it('is nobody signed out, and no guest', () => {
    expect(worksSomewhere(null)).toBe(false)
    expect(worksSomewhere(profileOf({ roles: ['CUSTOMER'] }))).toBe(false)
  })

  it('is anybody with a staff role anywhere', () => {
    expect(worksSomewhere(profileOf({ roles: ['CUSTOMER'] }, { restaurantId: 'r', roles: ['SERVER'] }))).toBe(true)
  })
})

describe('where work starts', () => {
  it.each(['MANAGER', 'OWNER'])('is management for a %s', (role) => {
    expect(homeAt(profileOf({ restaurantId: 'r', roles: [role] }), PLACE)).toBe('/uprava/tri-sesira')
  })

  it.each(['HOST', 'SERVER', 'BARTENDER'])('is the floor for a %s', (role) => {
    expect(homeAt(profileOf({ restaurantId: 'r', roles: [role] }), PLACE)).toBe('/sala/tri-sesira')
  })

  it('is the floor of a restaurant for whoever only runs another one', () => {
    const profile = profileOf({ restaurantId: 'other', roles: ['OWNER'] }, { restaurantId: 'r', roles: ['SERVER'] })

    expect(homeAt(profile, PLACE)).toBe('/sala/tri-sesira')
    expect(rolesAt(profile, 'r')).toEqual(['SERVER'])
  })
})

describe('what a grant allows', () => {
  it('is what it names', () => {
    const grant = { roles: ['SERVER'], permissions: ['order:create'] }

    expect(allows(grant, 'order:create')).toBe(true)
    expect(allows(grant, 'order:void')).toBe(false)
    expect(allows(undefined, 'order:create')).toBe(false)
  })

  it('is everything for an owner, whose grant is a star', () => {
    expect(allows({ roles: ['OWNER'], permissions: ['*'] }, 'staff:manage')).toBe(true)
  })
})
