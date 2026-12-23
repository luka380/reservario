import { screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { MemoryRouter, Route, Routes, useLocation } from 'react-router-dom'
import { render } from '@testing-library/react'
import { beforeEach, describe, expect, it } from 'vitest'
import '@/i18n'
import SignIn from '../SignIn'
import { fakeApi } from '@/test/api'
import { useSession } from '@/auth/session'

function Landed() {
  return <output data-testid="landed">{useLocation().pathname}</output>
}

async function signIn(scopes: unknown[], from?: string) {
  fakeApi({
    'POST /auth/login': () => ({
      accessToken: 'token',
      expiresInSeconds: 900,
      profile: { id: { value: 'u1' }, displayName: 'Ana', scopes },
    }),
    'GET /restaurants/r1': () => ({ id: { value: 'r1' }, slug: 'tri-sesira' }),
  })
  render(
    <MemoryRouter initialEntries={[{ pathname: '/prijava', state: from ? { from } : null }]}>
      <Routes>
        <Route path="/prijava" element={<SignIn />} />
        <Route path="*" element={<Landed />} />
      </Routes>
    </MemoryRouter>,
  )
  await userEvent.type(screen.getByLabelText('Email'), 'ana@example.com')
  await userEvent.type(screen.getByLabelText('Lozinka'), 'nije-prava-lozinka')
  await userEvent.click(screen.getByRole('button', { name: 'Prijavite se' }))
  return waitFor(() => screen.getByTestId('landed').textContent)
}

const at = (role: string) => [{ restaurantId: { value: 'r1' }, roles: [role] }]

describe('signing in', () => {
  beforeEach(() => useSession.setState({ accessToken: null, profile: null, restored: true }))

  it('lands a server on the floor', async () => {
    expect(await signIn(at('SERVER'), '/')).toBe('/sala/tri-sesira')
  })

  it('lands a manager on management', async () => {
    expect(await signIn(at('MANAGER'))).toBe('/uprava/tri-sesira')
  })

  it('leaves a guest on the landing page', async () => {
    expect(await signIn([{ roles: ['CUSTOMER'] }], '/')).toBe('/')
  })

  it('returns whoever was sent here to the page they asked for', async () => {
    expect(await signIn(at('MANAGER'), '/sala/tri-sesira/rezervacije')).toBe('/sala/tri-sesira/rezervacije')
  })
})
