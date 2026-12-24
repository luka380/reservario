import { act, screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { afterEach, beforeEach, describe, expect, it } from 'vitest'
import { Shell } from '../Shell'
import { chooseLanguage } from '@/i18n'
import { fakeApi } from '@/test/api'
import { renderAt, signInAs } from '@/test/render'
import { useSession } from '@/auth/session'

const SESIRA = { id: { value: 'r1' }, slug: 'tri-sesira', name: 'Tri šešira' }
const DORCOL = { id: { value: 'r2' }, slug: 'dorcol', name: 'Dorćol' }

const api = (...restaurants: object[]) =>
  fakeApi({
    'GET /restaurants/mine': () => ({ restaurants }),
    'GET /notifications/unread-count': () => ({ count: 0 }),
  })

const link = (name: string) => screen.queryByRole('link', { name })

describe('the header', () => {
  beforeEach(() => useSession.setState({ accessToken: null, profile: null }))

  it('gives somebody signed out the way back to a booking made without an account', () => {
    api()
    renderAt('/', <Shell>stranica</Shell>)

    expect(link('Pronađi rezervaciju')).toHaveAttribute('href', '/rezervacija')
    expect(link('Prijavi se')).toBeInTheDocument()
  })

  it('offers a guest no way into the staff screens, and does not ask where they work', () => {
    const calls = api()
    signInAs({ roles: ['CUSTOMER'] })
    renderAt('/', <Shell>stranica</Shell>)

    expect(link('Moje rezervacije')).toBeInTheDocument()
    expect(link('Sala')).toBeNull()
    expect(calls.map((call) => call.url)).not.toContain('/restaurants/mine')
  })

  it('takes a server to the floor and not to management', async () => {
    api(SESIRA)
    signInAs({ restaurantId: 'r1', roles: ['SERVER'] })
    renderAt('/', <Shell>stranica</Shell>)

    expect(await screen.findByRole('link', { name: 'Sala' })).toHaveAttribute('href', '/sala/tri-sesira')
    expect(link('Uprava')).toBeNull()
  })

  it('takes an owner to both', async () => {
    api(SESIRA)
    signInAs({ restaurantId: 'r1', roles: ['OWNER'] })
    renderAt('/', <Shell>stranica</Shell>)

    expect(await screen.findByRole('link', { name: 'Uprava' })).toHaveAttribute('href', '/uprava/tri-sesira')
    expect(link('Sala')).toBeInTheDocument()
  })

  it('follows the restaurant in the address, for somebody who works at two', async () => {
    api(SESIRA, DORCOL)
    signInAs({ restaurantId: 'r1', roles: ['MANAGER'] }, { restaurantId: 'r2', roles: ['SERVER'] })
    renderAt('/sala/dorcol', <Shell>stranica</Shell>)

    await waitFor(() => expect(link('Sala')).toHaveAttribute('href', '/sala/dorcol'))
    expect(link('Uprava')).toBeNull()
    expect(link('Moji restorani')).toBeInTheDocument()
  })

  it('goes straight to the one that is still open, and keeps the closed one within reach', async () => {
    api(DORCOL, { ...SESIRA, status: 'RETIRED' })
    signInAs({ restaurantId: 'r1', roles: ['OWNER'] }, { restaurantId: 'r2', roles: ['OWNER'] })
    renderAt('/', <Shell>stranica</Shell>)

    expect(await screen.findByRole('link', { name: 'Uprava' })).toHaveAttribute('href', '/uprava/dorcol')
    expect(link('Moji restorani')).toBeInTheDocument()
  })
})

describe('the reminder to confirm an address', () => {
  it('goes away by itself once that was done in another browser', async () => {
    const profile = { id: { value: 'u1' }, email: 'ana@example.com', displayName: 'Ana' }
    signInAs({ roles: ['CUSTOMER'] })
    const { accessToken, profile: mine } = useSession.getState()
    useSession.setState({ profile: { ...mine!, emailVerified: false } })
    let confirmed = false
    fakeApi({
      'GET /notifications/unread-count': () => ({ count: 0 }),
      'GET /auth/me': () => ({ ...profile, emailVerified: confirmed }),
      'POST /auth/refresh': () => ({ accessToken, profile: { ...profile, emailVerified: true } }),
    })
    renderAt('/', <Shell>stranica</Shell>)
    expect(await screen.findByRole('button', { name: 'Pošalji link ponovo' })).toBeVisible()

    confirmed = true
    act(() => void document.dispatchEvent(new Event('visibilitychange', { bubbles: true })))

    await waitFor(() => expect(screen.queryByRole('button', { name: 'Pošalji link ponovo' })).toBeNull())
  })
})

describe('the language switch', () => {
  beforeEach(() => useSession.setState({ accessToken: null, profile: null }))
  afterEach(() => act(() => chooseLanguage('sr')))

  it('turns the page to English and remembers it', async () => {
    api()
    renderAt('/', <Shell>stranica</Shell>)

    await userEvent.click(screen.getByRole('button', { name: 'Jezik' }))

    expect(await screen.findByRole('link', { name: 'Sign in' })).toBeInTheDocument()
    expect(document.documentElement.lang).toBe('en')
    expect(localStorage.getItem('reservario.language')).toBe('en')
  })
})
