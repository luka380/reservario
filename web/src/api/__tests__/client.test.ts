import { beforeEach, describe, expect, it } from 'vitest'
import type { AxiosAdapter, AxiosRequestConfig } from 'axios'
import { auth, http } from '../client'
import { useSession } from '@/auth/session'

const PROFILE = {
  id: { value: '01a055df-01e2-7efe-8b25-6617303bc879' },
  email: 'ana@example.com',
  displayName: 'Ana Jovanović',
  phone: '',
  scopes: [],
  permVersion: 1,
  emailVerified: true,
}

/** Records every request so a test can assert how many of a kind were made. */
function adapterFor(handle: (config: AxiosRequestConfig) => unknown): {
  adapter: AxiosAdapter
  calls: AxiosRequestConfig[]
} {
  const calls: AxiosRequestConfig[] = []
  // Axios requires the adapter to return a promise; this fake has nothing to wait for.
  // eslint-disable-next-line @typescript-eslint/require-await
  const adapter: AxiosAdapter = async (config) => {
    calls.push(config)
    const result = handle(config) as { status: number; data: unknown }
    const response = {
      data: result.data,
      status: result.status,
      statusText: '',
      headers: {},
      config: config as never,
    }
    if (result.status >= 400) {
      const error = Object.assign(new Error(`status ${result.status}`), {
        isAxiosError: true,
        config,
        response,
        toJSON: () => ({}),
      })
      throw error
    }
    return response
  }
  return { adapter, calls }
}

describe('the api client', () => {
  beforeEach(() => {
    localStorage.clear()
    localStorage.setItem('reservario.signed-in', '1')
    useSession.setState({ accessToken: 'expired-token', profile: null })
  })

  it('refreshes once when several requests fail at the same moment', async () => {
    let refreshed = 0
    const { adapter, calls } = adapterFor((config) => {
      if (config.url === '/auth/refresh') {
        refreshed += 1
        return { status: 200, data: { accessToken: 'fresh', expiresInSeconds: 900, profile: PROFILE } }
      }
      const token = (config.headers as Record<string, string>)['Authorization']
      return token === 'Bearer fresh'
        ? { status: 200, data: { ok: true } }
        : { status: 401, data: { title: 'UNAUTHENTICATED', status: 401, detail: 'istekao' } }
    })
    http.defaults.adapter = adapter

    const results = await Promise.all([
      http.get('/restaurants'),
      http.get('/notifications'),
      http.get('/me/reservations'),
    ])

    expect(results.every((r) => r.status === 200)).toBe(true)
    expect(refreshed).toBe(1)
    // Rotating refresh tokens mean a second refresh would present a spent token, which
    // identity-service reads as theft and answers by revoking the whole family.
    expect(calls.filter((c) => c.url === '/auth/refresh')).toHaveLength(1)
  })

  it('signs the user out when the refresh itself fails', async () => {
    const { adapter } = adapterFor((config) =>
      config.url === '/auth/refresh'
        ? { status: 401, data: { title: 'UNAUTHENTICATED', status: 401, detail: 'opozvana' } }
        : { status: 401, data: { title: 'UNAUTHENTICATED', status: 401, detail: 'istekao' } },
    )
    http.defaults.adapter = adapter

    await expect(http.get('/notifications')).rejects.toThrow()

    expect(useSession.getState().accessToken).toBeNull()
  })

  it('does not retry a request that has already been retried', async () => {
    const { adapter, calls } = adapterFor((config) =>
      config.url === '/auth/refresh'
        ? { status: 200, data: { accessToken: 'fresh', expiresInSeconds: 900, profile: PROFILE } }
        : { status: 401, data: { title: 'UNAUTHENTICATED', status: 401, detail: 'i dalje' } },
    )
    http.defaults.adapter = adapter

    await expect(http.get('/notifications')).rejects.toThrow()

    // One original, one retry after the refresh, and then it stops.
    expect(calls.filter((c) => c.url === '/notifications')).toHaveLength(2)
  })

  it('never tries to refresh a refresh', async () => {
    const { adapter, calls } = adapterFor(() => ({
      status: 401,
      data: { title: 'UNAUTHENTICATED', status: 401, detail: 'nema kolačića' },
    }))
    http.defaults.adapter = adapter

    await auth.restore()

    expect(useSession.getState().accessToken).toBeNull()
    expect(calls).toHaveLength(1)
  })

  it('restores the session once, however many ask for it', async () => {
    const { adapter, calls } = adapterFor((config) =>
      config.url === '/auth/refresh'
        ? { status: 200, data: { accessToken: 'fresh', expiresInSeconds: 900, profile: PROFILE } }
        : (config.headers as Record<string, string>)['Authorization'] === 'Bearer fresh'
          ? { status: 200, data: { ok: true } }
          : { status: 401, data: { title: 'UNAUTHENTICATED', status: 401, detail: 'istekao' } },
    )
    http.defaults.adapter = adapter

    // What a page load does under StrictMode, plus a query that got its 401 first.
    await Promise.all([auth.restore(), auth.restore(), http.get('/notifications')])

    expect(useSession.getState().accessToken).toBe('fresh')
    expect(calls.filter((c) => c.url === '/auth/refresh')).toHaveLength(1)
  })

  it('keeps the session when the server cannot be reached', async () => {
    const { adapter } = adapterFor((config) => (config.url === '/auth/refresh' ? { status: 503, data: '' } : { status: 401, data: { title: 'UNAUTHENTICATED' } }))
    http.defaults.adapter = adapter

    await expect(http.get('/notifications')).rejects.toThrow()

    expect(useSession.getState().accessToken).toBe('expired-token')
  })

  it('repeats an attempt whose answer never came, and starts a new one after an answer', async () => {
    let answer = 503
    const { adapter, calls } = adapterFor(() => ({
      status: answer,
      data: { accessToken: 'fresh', expiresInSeconds: 900, profile: PROFILE },
    }))
    http.defaults.adapter = adapter

    // The page was reloaded before the first answer: the next load has to say it is the same try.
    await expect(auth.restore()).rejects.toThrow()
    answer = 200
    await auth.restore()
    await auth.restore()

    const attempts = calls.map((call) => (JSON.parse(call.data as string) as { attemptId: string }).attemptId)
    expect(attempts[1]).toBe(attempts[0])
    expect(attempts[2]).not.toBe(attempts[0])
  })

  it('asks for nothing when nobody has signed in on this browser', async () => {
    localStorage.clear()
    const { adapter, calls } = adapterFor(() => ({ status: 401, data: {} }))
    http.defaults.adapter = adapter

    await auth.restore()

    expect(calls).toHaveLength(0)
  })

  it('decodes an int64 that arrived as a JSON string', async () => {
    const { decode } = await import('../decode')
    const { MoneySchema } = await import('@/api/gen/reservario/common/v1/common_pb.js')

    const money = decode(MoneySchema, { amountMinor: '486000', currency: 'RSD' })

    expect(money.amountMinor).toBe(486000n)
    expect(money.currency).toBe('RSD')
  })
})
