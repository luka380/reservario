import { screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { beforeEach, describe, expect, it } from 'vitest'
import { NotificationBell } from '../NotificationBell'
import { fakeApi } from '@/test/api'
import { renderAt, signInAs } from '@/test/render'

/** A server that remembers what has been read, because the badge is only right if it does. */
function api(titles: string[]) {
  let unread = titles.length
  return fakeApi({
    'GET /notifications/unread-count': () => ({ count: unread }),
    'GET /notifications': () => ({
      notifications: titles.map((title, i) => ({
        id: { value: `n${i}` },
        title,
        body: 'Tri šešira, 19:00',
        createdAt: '2026-12-23T18:00:00Z',
        read: unread === 0,
      })),
    }),
    'POST /notifications/read-all': () => {
      unread = 0
      return null
    },
  })
}

describe('the notification bell', () => {
  beforeEach(() => signInAs({ roles: ['CUSTOMER'] }))

  it('says how many are unread before anybody opens it', async () => {
    api(['Rezervacija je potvrđena', 'Rezervacija je izmenjena'])
    renderAt('/', <NotificationBell />)

    expect(await screen.findByRole('button', { name: '2 nepročitana obaveštenja' })).toBeInTheDocument()
  })

  it('lists them, and clears the count when they are marked read', async () => {
    api(['Rezervacija je potvrđena'])
    renderAt('/', <NotificationBell />)

    await userEvent.click(await screen.findByRole('button', { name: '1 nepročitano obaveštenje' }))
    expect(await screen.findByText('Rezervacija je potvrđena')).toBeInTheDocument()
    await userEvent.click(screen.getByRole('button', { name: 'Označi sve kao pročitano' }))

    await waitFor(() => expect(screen.getByRole('button', { name: 'Obaveštenja' })).toBeInTheDocument())
  })

  it('says so when there is nothing', async () => {
    api([])
    renderAt('/', <NotificationBell />)

    await userEvent.click(await screen.findByRole('button', { name: 'Obaveštenja' }))
    expect(await screen.findByText('Nema obaveštenja.')).toBeInTheDocument()
  })

  it('closes on Escape', async () => {
    api([])
    renderAt('/', <NotificationBell />)

    await userEvent.click(await screen.findByRole('button', { name: 'Obaveštenja' }))
    await screen.findByText('Nema obaveštenja.')
    await userEvent.keyboard('{Escape}')
    expect(screen.queryByText('Nema obaveštenja.')).toBeNull()
  })
})
