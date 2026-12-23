import { screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { render } from '@testing-library/react'
import { MemoryRouter, Route, Routes, useLocation } from 'react-router-dom'
import { beforeEach, describe, expect, it } from 'vitest'
import '@/i18n'
import SignIn from '../SignIn'
import SignUp from '../SignUp'
import { useSession } from '@/auth/session'
import { fakeApi } from '@/test/api'
import { problem, RESTAURANT } from '@/test/data'

function Landed() {
  return <output data-testid="landed">{useLocation().pathname}</output>
}

function open(path: string, scopes: unknown[], from?: string) {
  const session = () => ({ accessToken: 'token', profile: { id: { value: 'u1' }, displayName: 'Ana', scopes } })
  const calls = fakeApi({
    'POST /auth/login': (body) =>
      (body as { password: string }).password === 'prava-lozinka1' ? session() : problem(401, 'UNAUTHENTICATED', 'Pogrešna e-adresa ili lozinka'),
    'POST /auth/register': session,
    'GET /restaurants/mine': () => ({ restaurants: [RESTAURANT] }),
  })
  render(
    <QueryClientProvider client={new QueryClient()}>
      <MemoryRouter initialEntries={[{ pathname: path, state: from ? { from } : null }]}>
        <Routes>
          <Route path="/prijava" element={<SignIn />} />
          <Route path="/registracija" element={<SignUp />} />
          <Route path="*" element={<Landed />} />
        </Routes>
      </MemoryRouter>
    </QueryClientProvider>,
  )
  return calls
}

async function signIn(password = 'prava-lozinka1') {
  await userEvent.type(screen.getByLabelText('E-adresa'), 'ana@example.com')
  await userEvent.type(screen.getByLabelText('Lozinka'), password)
  await userEvent.click(screen.getByRole('button', { name: 'Prijavi se' }))
}

const landed = () => waitFor(() => screen.getByTestId('landed').textContent)
const at = (role: string) => [{ restaurantId: { value: 'r1' }, roles: [role] }]

describe('signing in', () => {
  beforeEach(() => useSession.setState({ accessToken: null, profile: null }))

  it.each([
    ['SERVER', '/sala/tri-sesira'],
    ['MANAGER', '/uprava/tri-sesira'],
  ])('takes a %s to work', async (role, path) => {
    open('/prijava', at(role), '/')
    await signIn()

    expect(await landed()).toBe(path)
  })

  it('leaves a guest on the front page', async () => {
    open('/prijava', [{ roles: ['CUSTOMER'] }])
    await signIn()

    expect(await landed()).toBe('/')
  })

  it('goes back to the page that asked for it, even for staff', async () => {
    open('/prijava', at('MANAGER'), '/r/tri-sesira/rezervacija')
    await signIn()

    expect(await landed()).toBe('/r/tri-sesira/rezervacija')
  })

  it('says what was wrong and stays', async () => {
    open('/prijava', [])
    await signIn('pogresna-lozinka1')

    expect(await screen.findByRole('alert')).toHaveTextContent('Pogrešna e-adresa ili lozinka')
    expect(useSession.getState().accessToken).toBeNull()
  })
})

describe('signing up', () => {
  beforeEach(() => useSession.setState({ accessToken: null, profile: null }))

  it('goes back to the page somebody was sent from, by way of the sign-in page', async () => {
    open('/prijava', [{ roles: ['CUSTOMER'] }], '/r/tri-sesira/rezervacija')
    await userEvent.click(screen.getByRole('link', { name: 'Nemate nalog?' }))
    await userEvent.type(screen.getByLabelText('Ime i prezime'), 'Ana Jovanović')
    await userEvent.type(screen.getByLabelText(/E-adresa/), 'ana@example.com')
    await userEvent.type(screen.getByLabelText(/Lozinka/), 'prava-lozinka1')
    await userEvent.click(screen.getByRole('button', { name: 'Napravi nalog' }))

    expect(await landed()).toBe('/r/tri-sesira/rezervacija')
  })
})
