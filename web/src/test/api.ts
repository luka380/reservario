import type { AxiosAdapter } from 'axios'
import { http } from '@/api/client'

export interface FakeCall {
  method: string
  url: string
  body: unknown
  params?: Record<string, unknown>
}

/**
 * Answers the API from a table of routes, recording what was asked.
 *
 * Swapped in at the axios adapter rather than by mocking the client, so a component test
 * still goes through the real paths, the real interceptors and the real protobuf decoding.
 */
export function fakeApi(routes: Record<string, (body: unknown) => unknown>): FakeCall[] {
  const calls: FakeCall[] = []
  // Axios requires the adapter to return a promise; this fake has nothing to wait for.
  // eslint-disable-next-line @typescript-eslint/require-await
  const adapter: AxiosAdapter = async (config) => {
    const method = (config.method ?? 'get').toUpperCase()
    const url = config.url ?? ''
    const body: unknown = typeof config.data === 'string' ? JSON.parse(config.data) : config.data
    calls.push({ method, url, body, params: config.params as Record<string, unknown> | undefined })

    const route = routes[`${method} ${url}`]
    // Null is what an endpoint with nothing to say answers.
    const data = route ? route(body) : { title: 'NOT_FOUND', status: 404, detail: `${method} ${url}` }
    const status = (data as { status?: unknown } | null)?.status
    const response = {
      data,
      status: typeof status === 'number' ? status : 200,
      statusText: '',
      headers: {},
      config,
    }
    if (response.status >= 400) {
      throw Object.assign(new Error(`status ${response.status}`), {
        isAxiosError: true,
        config,
        response,
        toJSON: () => ({}),
      })
    }
    return response
  }
  http.defaults.adapter = adapter
  return calls
}
