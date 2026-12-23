import { describe, expect, it } from 'vitest'
import { homeAreaOf, workplaceOf } from '../workplace'
import { profileOf } from '@/test/render'

describe('where somebody works', () => {
  it('is nowhere for a guest', () => {
    expect(workplaceOf(null)).toBeUndefined()
    expect(workplaceOf(profileOf())).toBeUndefined()
    expect(workplaceOf(profileOf({ roles: ['CUSTOMER'] }))).toBeUndefined()
  })

  it('is the restaurant their staff role is held at, not one they only dine at', () => {
    const profile = profileOf(
      { roles: ['CUSTOMER'] },
      { restaurantId: 'r-guest', roles: ['CUSTOMER'] },
      { restaurantId: 'r-work', roles: ['SERVER'] },
    )

    expect(workplaceOf(profile)).toBe('r-work')
  })
})

describe('where signing in lands', () => {
  it('is management for whoever runs the place', () => {
    for (const role of ['MANAGER', 'OWNER']) {
      expect(homeAreaOf(profileOf({ restaurantId: 'r', roles: [role] }), 'r')).toBe('uprava')
    }
  })

  it('is the floor for whoever works it', () => {
    for (const role of ['HOST', 'SERVER']) {
      expect(homeAreaOf(profileOf({ restaurantId: 'r', roles: [role] }), 'r')).toBe('sala')
    }
  })

  it('is the guest site for a bartender, who may not read the book the floor is drawn from', () => {
    expect(homeAreaOf(profileOf({ restaurantId: 'r', roles: ['BARTENDER'] }), 'r')).toBeNull()
  })
})
