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

describe('a restaurant that has closed for good', () => {
  beforeEach(() => signInAs({ restaurantId: 'r1', roles: ['OWNER'] }))

  const closed = () =>
    fakeApi({
      'GET /restaurants/tri-sesira': () => ({ ...RESTAURANT, status: 'RETIRED' }),
      'GET /me/permissions': () => ({ roles: [], permissions: ['*'] }),
      'GET /restaurants/r1/timeline': () => ({ entries: [] }),
      'GET /restaurants/r1/takings': () => ({ days: [], methods: [], bestSellers: [] }),
      'GET /restaurants/r1/schedule/days': () => ({ days: [] }),
    })

  it('says so instead of what is left to do before guests can book, and leads to what is kept', async () => {
    closed()
    renderAt('/uprava/tri-sesira', <AppRoutes />)

    expect(await screen.findByText('Restoran je trajno zatvoren.')).toBeInTheDocument()
    expect(screen.queryByText('Pre nego što gosti mogu da rezervišu')).toBeNull()
    expect(screen.queryByRole('button', { name: 'Objavi restoran' })).toBeNull()
    expect(screen.getByRole('link', { name: 'Računi' })).toHaveAttribute('href', '/sala/tri-sesira/racuni')
    expect(screen.getAllByRole('link', { name: 'Istorija' })[0]).toHaveAttribute('href', '/uprava/tri-sesira/istorija')
  })

  it('has no pages left for changing it', async () => {
    closed()
    renderAt('/uprava/tri-sesira/sala', <AppRoutes />)

    expect(await screen.findByText('Restoran je trajno zatvoren.')).toBeInTheDocument()
    for (const name of ['Plan sale', 'Radno vreme', 'Jelovnik', 'Podešavanja']) expect(screen.queryByRole('link', { name })).toBeNull()
  })
})
