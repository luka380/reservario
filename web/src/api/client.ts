import axios, {
  type AxiosInstance,
  type AxiosRequestConfig,
  type InternalAxiosRequestConfig,
} from 'axios'
import { sessionSnapshot, useSession } from '@/auth/session'
import { decode } from './decode'
import { ApiError, toApiError } from './problem'
import {
  type AuthTokens,
  UserProfileSchema,
} from '@/api/gen/reservario/identity/v1/identity_service_pb.js'

const BASE_URL = import.meta.env['VITE_API_URL'] ?? '/api'

/** Marks a request that has already been retried once, so a loop cannot form. */
interface Retryable extends InternalAxiosRequestConfig {
  __retried?: boolean
  __skipAuthRefresh?: boolean
}

export const http: AxiosInstance = axios.create({
  baseURL: BASE_URL,
  // The refresh token is an httpOnly cookie; without this the browser never sends it.
  withCredentials: true,
  headers: { 'Content-Type': 'application/json' },
})

http.interceptors.request.use((config) => {
  const token = sessionSnapshot().accessToken
  if (token) config.headers.Authorization = `Bearer ${token}`
  return config
})

/**
 * The refresh in flight, if any.
 *
 * One promise shared by every request that got a 401, so a screen that fires six queries
 * at once performs one refresh and not six. Six would be worse than wasteful: refresh
 * tokens rotate, so the second one to arrive presents a token the first already spent —
 * which identity-service correctly reads as theft and revokes the whole family, signing
 * the user out for doing nothing but loading a page.
 */
let refreshInFlight: Promise<string> | null = null

/** Set by the router so a dead session lands on the login screen instead of a blank page. */
let onSessionLost: (() => void) | null = null

export function setSessionLostHandler(handler: () => void) {
  onSessionLost = handler
}

async function refreshAccessToken(): Promise<string> {
  refreshInFlight ??= (async () => {
    try {
      const { data } = await http.post<unknown>(
        '/auth/refresh',
        {},
        { __skipAuthRefresh: true } as AxiosRequestConfig,
      )
      const body = data as { accessToken: string; profile: unknown }
      const profile = decode(UserProfileSchema, body.profile)
      useSession.getState().signedIn(body.accessToken, profile)
      return body.accessToken
    } catch (failure) {
      useSession.getState().signedOut()
      onSessionLost?.()
      throw toApiError(failure)
    } finally {
      refreshInFlight = null
    }
  })()
  return refreshInFlight
}

http.interceptors.response.use(
  (response) => response,
  async (failure: unknown) => {
    if (!axios.isAxiosError(failure) || !failure.config) throw toApiError(failure)
    const config = failure.config as Retryable

    const recoverable =
      failure.response?.status === 401 && !config.__retried && !config.__skipAuthRefresh
    if (!recoverable) throw toApiError(failure)

    config.__retried = true
    const token = await refreshAccessToken()
    config.headers.Authorization = `Bearer ${token}`
    return http.request(config)
  },
)

/** Exposed for tests, which need each case to start with no refresh half-done. */
export function resetAuthState() {
  refreshInFlight = null
}

// ---- the shapes the auth endpoints return -----------------------------------

export interface Session {
  accessToken: string
  expiresInSeconds: number
  profile: ReturnType<typeof decode<typeof UserProfileSchema>>
}

function toSession(data: unknown): Session {
  const body = data as { accessToken: string; expiresInSeconds: number; profile: unknown }
  return {
    accessToken: body.accessToken,
    expiresInSeconds: body.expiresInSeconds,
    profile: decode(UserProfileSchema, body.profile),
  }
}

export const auth = {
  async register(input: {
    email: string
    password: string
    displayName: string
    phone?: string
  }): Promise<Session> {
    const { data } = await http.post('/auth/register', input, {
      __skipAuthRefresh: true,
    } as AxiosRequestConfig)
    return toSession(data)
  },

  async login(input: { email: string; password: string }): Promise<Session> {
    const { data } = await http.post('/auth/login', input, {
      __skipAuthRefresh: true,
    } as AxiosRequestConfig)
    return toSession(data)
  },

  /**
   * Restores a session from the cookie on a cold load.
   *
   * A failure here is the ordinary case for a visitor who has never signed in, so it
   * resolves to null rather than throwing into an error boundary.
   */
  async restore(): Promise<Session | null> {
    try {
      const { data } = await http.post(
        '/auth/refresh',
        {},
        { __skipAuthRefresh: true } as AxiosRequestConfig,
      )
      return toSession(data)
    } catch {
      return null
    }
  },

  async logout(): Promise<void> {
    await http.post('/auth/logout', {}, { __skipAuthRefresh: true } as AxiosRequestConfig)
  },
}

export type { AuthTokens }
export { ApiError }
