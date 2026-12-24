import { screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { describe, expect, it } from 'vitest'
import Settings from '../Settings'
import { fakeApi } from '@/test/api'
import { problem, RESTAURANT } from '@/test/data'
import { renderHere } from '@/test/render'

const api = () =>
  fakeApi({
    'GET /restaurants/r1/photos': () => ({ photos: [] }),
    'PUT /restaurants/r1': (body) => ({ ...RESTAURANT, ...(body as object) }),
  })

describe('the settings of a restaurant', () => {
  it('say that they were saved', async () => {
    const calls = api()
    renderHere(<Settings />, 'restaurant:write')

    await userEvent.type(screen.getByLabelText(/Poreski broj/), '100234567')
    await userEvent.click(screen.getByRole('button', { name: 'Sačuvaj' }))

    expect(await screen.findByText('Sačuvano.')).toBeInTheDocument()
    expect(calls.find((call) => call.method === 'PUT')?.body).toMatchObject({ taxNumber: '100234567', status: 'ACTIVE' })
  })

  it('close it for good only once its name has been typed', async () => {
    const calls = api()
    renderHere(<Settings />, 'restaurant:write')

    await userEvent.click(screen.getByRole('button', { name: 'Zatvori restoran zauvek' }))
    const dialog = within(screen.getByRole('dialog'))
    const confirm = dialog.getByRole('button', { name: 'Zatvori restoran zauvek' })
    expect(confirm).toBeDisabled()
    await userEvent.type(dialog.getByLabelText(/Upišite ime/), RESTAURANT.name)
    await userEvent.click(confirm)

    await waitFor(() => expect(screen.getByTestId('path')).toHaveTextContent('/moji-restorani'))
    expect(calls.find((call) => call.method === 'PUT')?.body).toMatchObject({ status: 'RETIRED' })
  })

  it('do not close it while a table is open, and say which', async () => {
    fakeApi({
      'GET /restaurants/r1/photos': () => ({ photos: [] }),
      'PUT /restaurants/r1': () => problem(409, 'CONFLICT', 'Pre zatvaranja naplatite račune i oslobodite stolove: T1, T5'),
    })
    renderHere(<Settings />, 'restaurant:write')

    await userEvent.click(screen.getByRole('button', { name: 'Zatvori restoran zauvek' }))
    const dialog = within(screen.getByRole('dialog'))
    await userEvent.type(dialog.getByLabelText(/Upišite ime/), RESTAURANT.name)
    await userEvent.click(dialog.getByRole('button', { name: 'Zatvori restoran zauvek' }))

    expect(await dialog.findByRole('alert')).toHaveTextContent('T1, T5')
    expect(screen.getByTestId('path')).toHaveTextContent('/')
  })
})
