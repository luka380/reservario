import { screen } from '@testing-library/react'
import { beforeEach, describe, expect, it } from 'vitest'
import { AppRoutes } from '../AppRoutes'
import { useSession } from '@/auth/session'
import { fakeApi } from '@/test/api'
import { RESTAURANT } from '@/test/data'
import { renderAt, signInAs } from '@/test/render'

const api = (permissions: string[]) =>
  fakeApi({
    'GET /restaurants/tri-sesira': () => RESTAURANT,
    'GET /me/permissions': () => ({ roles: [], permissions }),
    'GET /restaurants/r1/staff': () => ({ staff: [] }),
  })

describe('addresses', () => {
  beforeEach(() => useSession.setState({ accessToken: null, profile: null }))

  it('that lead nowhere say so', async () => {
    renderAt('/nema/ovoga', <AppRoutes />)

    expect(await screen.findByRole('heading', { name: 'Ove strane nema' })).toBeInTheDocument()
  })

  it('that need an account ask for one', async () => {
    renderAt('/uprava/tri-sesira/osoblje', <AppRoutes />)

    expect(await screen.findByRole('button', { name: 'Prijavi se' })).toBeInTheDocument()
  })

  it('say whom to ask when somebody may not open them', async () => {
    api(['reservation:read'])
    signInAs({ restaurantId: 'r1', roles: ['SERVER'] })
    renderAt('/uprava/tri-sesira/osoblje', <AppRoutes />)

    expect(await screen.findByRole('alert')).toHaveTextContent('Obratite se menadžeru ili vlasniku restorana.')
  })

  it('open for an owner, whose permission is a star', async () => {
    api(['*'])
    signInAs({ restaurantId: 'r1', roles: ['OWNER'] })
    renderAt('/uprava/tri-sesira/osoblje', <AppRoutes />)

    expect(await screen.findByRole('heading', { name: 'Osoblje' })).toBeInTheDocument()
    expect(screen.getByRole('link', { name: 'Podešavanja' })).toBeInTheDocument()
  })
})
