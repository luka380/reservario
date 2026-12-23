import { screen, waitFor } from '@testing-library/react'
import { beforeEach, describe, expect, it } from 'vitest'
import { Shell } from '../Shell'
import { fakeApi } from '@/test/api'
import { renderAt, signInAs } from '@/test/render'
import { useSession } from '@/auth/session'

const RESTAURANT = { id: { value: 'r1' }, slug: 'tri-sesira', name: 'Tri šešira' }

function api(permissions: string[]) {
  return fakeApi({
    'GET /restaurants/r1': () => RESTAURANT,
    'GET /restaurants/tri-sesira': () => RESTAURANT,
    'GET /me/permissions': () => ({ restaurantId: 'r1', roles: [], permissions }),
    'GET /notifications/unread-count': () => ({ count: 0 }),
  })
}

const link = (name: string) => screen.queryByRole('link', { name })

describe('the header', () => {
  beforeEach(() => useSession.setState({ accessToken: null, profile: null, restored: true }))

  it('offers a guest no way into the staff screens', async () => {
    api([])
    signInAs({ roles: ['CUSTOMER'] })
    renderAt('/', <Shell>stranica</Shell>)

    expect(await screen.findByRole('link', { name: 'Moje rezervacije' })).toBeInTheDocument()
    expect(link('Sala')).toBeNull()
    expect(link('Uprava')).toBeNull()
  })

  it('takes a server to the floor and nowhere they would be refused', async () => {
    api(['reservation:read', 'order:create'])
    signInAs({ restaurantId: 'r1', roles: ['SERVER'] })
    renderAt('/', <Shell>stranica</Shell>)

    expect(await screen.findByRole('link', { name: 'Sala' })).toHaveAttribute('href', '/sala/tri-sesira')
    expect(link('Danas')).toBeNull()
    expect(link('Uprava')).toBeNull()
  })

  it("gives a host today's schedule as well", async () => {
    api(['reservation:read', 'schedule:write:today'])
    signInAs({ restaurantId: 'r1', roles: ['HOST'] })
    renderAt('/', <Shell>stranica</Shell>)

    expect(await screen.findByRole('link', { name: 'Danas' })).toHaveAttribute('href', '/sala/tri-sesira/danas')
    expect(link('Uprava')).toBeNull()
  })

  it('gives a manager all three', async () => {
    api(['reservation:read', 'schedule:write:today', 'schedule:write:template', 'staff:read'])
    signInAs({ restaurantId: 'r1', roles: ['MANAGER'] })
    renderAt('/', <Shell>stranica</Shell>)

    expect(await screen.findByRole('link', { name: 'Uprava' })).toHaveAttribute('href', '/uprava/tri-sesira')
    expect(link('Sala')).toBeInTheDocument()
    expect(link('Danas')).toBeInTheDocument()
  })

  it('follows the restaurant in the address, for somebody who works at two', async () => {
    fakeApi({
      'GET /restaurants/dorcol': () => ({ id: { value: 'r2' }, slug: 'dorcol', name: 'Dorćol' }),
      'GET /me/permissions': () => ({ restaurantId: 'r2', roles: [], permissions: ['reservation:read'] }),
      'GET /notifications/unread-count': () => ({ count: 0 }),
    })
    signInAs({ restaurantId: 'r1', roles: ['MANAGER'] }, { restaurantId: 'r2', roles: ['SERVER'] })
    renderAt('/sala/dorcol', <Shell>stranica</Shell>)

    await waitFor(() => expect(link('Sala')).toHaveAttribute('href', '/sala/dorcol'))
  })
})
