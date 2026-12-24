import { screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { beforeEach, describe, expect, it } from 'vitest'
import { create } from '@bufbuild/protobuf'
import { UserProfileSchema } from '@/api/gen/reservario/identity/v1/identity_service_pb.js'
import Account from '../Account'
import { useSession } from '@/auth/session'
import { fakeApi } from '@/test/api'
import { problem } from '@/test/data'
import { renderAt } from '@/test/render'

const ANA = { displayName: 'Ana Jović', email: 'ana@example.com', emailVerified: true, phone: '' }

function api(routes: Record<string, (body: unknown) => unknown> = {}) {
  let details: object = {}
  return fakeApi({
    'PUT /auth/me': (body) => (details = { ...ANA, ...(body as object) }),
    'POST /auth/refresh': () => ({ accessToken: 'renewed', profile: { ...ANA, ...details } }),
    'POST /auth/password/change': () => null,
    'POST /auth/email/change': () => null,
    ...routes,
  })
}

describe('my account', () => {
  beforeEach(() => useSession.setState({ accessToken: 'token', profile: create(UserProfileSchema, ANA) }))

  it('can be given another name and phone number', async () => {
    api()
    renderAt('/nalog', <Account />)

    const name = screen.getByLabelText('Ime i prezime')
    await userEvent.clear(name)
    await userEvent.type(name, 'Ana Marković')
    await userEvent.type(screen.getByLabelText(/^Telefon/), '064 123 4567')
    await userEvent.click(screen.getByRole('button', { name: 'Sačuvaj' }))

    expect(await screen.findByText('Sačuvano.')).toBeInTheDocument()
    expect(useSession.getState().profile).toMatchObject({ displayName: 'Ana Marković', phone: '064 123 4567' })
  })

  it('stays on the old address until the link sent to the new one is opened', async () => {
    const calls = api()
    renderAt('/nalog', <Account />)

    await userEvent.type(screen.getByLabelText(/Nova e-adresa/), 'ana.nova@example.com')
    await userEvent.type(screen.getByLabelText('Vaša lozinka'), 'moja-lozinka1')
    await userEvent.click(screen.getByRole('button', { name: 'Promeni e-adresu' }))

    expect(await screen.findByText(/Link je poslat na ana.nova@example.com/)).toBeInTheDocument()
    expect(screen.getByText('ana@example.com')).toBeInTheDocument()
    expect(calls.at(-1)?.body).toEqual({ newEmail: 'ana.nova@example.com', currentPassword: 'moja-lozinka1' })
  })

  it('says why an address was refused', async () => {
    api({ 'POST /auth/email/change': () => problem(400, 'INVALID', 'Trenutna lozinka nije tačna') })
    renderAt('/nalog', <Account />)

    await userEvent.type(screen.getByLabelText(/Nova e-adresa/), 'ana.nova@example.com')
    await userEvent.type(screen.getByLabelText('Vaša lozinka'), 'nije-ova')
    await userEvent.click(screen.getByRole('button', { name: 'Promeni e-adresu' }))

    expect(await screen.findByRole('alert')).toHaveTextContent('Trenutna lozinka nije tačna')
  })

  it('gets a new token with a new password, since the old ones are worth nothing', async () => {
    api()
    renderAt('/nalog', <Account />)

    await userEvent.type(screen.getByLabelText('Trenutna lozinka'), 'stara-lozinka1')
    await userEvent.type(screen.getByLabelText(/Nova lozinka/), 'nova-lozinka-22')
    await userEvent.click(screen.getByRole('button', { name: 'Promena lozinke' }))

    await waitFor(() => expect(useSession.getState().accessToken).toBe('renewed'))
    expect(await screen.findByText(/Ostali uređaji su odjavljeni/)).toBeInTheDocument()
  })
})
