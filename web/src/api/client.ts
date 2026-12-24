import axios, { type AxiosRequestConfig, type InternalAxiosRequestConfig } from 'axios'
import { mayHaveSession, sessionSnapshot, useSession } from '@/auth/session'
import { language } from '@/i18n'
import { decode } from './decode'
import { isStatus, toApiError } from './problem'
import { UserProfileSchema, type UserProfile } from '@/api/gen/reservario/identity/v1/identity_service_pb.js'

interface RequestOptions extends AxiosRequestConfig {
  /** For requests whose 401 means "wrong password" or "no session", not "token expired". */
  skipRefresh?: boolean
}
type Attempt = InternalAxiosRequestConfig & RequestOptions & { retried?: boolean }

export const http = axios.create({
  baseURL: (import.meta.env['VITE_API_URL'] as string | undefined) ?? '/api',
  // The refresh token is an httpOnly cookie; without this the browser never sends it.
  withCredentials: true,
  headers: { 'Content-Type': 'application/json' },
})

http.interceptors.request.use((config) => {
  const token = sessionSnapshot().accessToken
  if (token) config.headers.Authorization = `Bearer ${token}`
  config.headers['Accept-Language'] = language()
  return config
})

http.interceptors.response.use(
  (response) => response,
  async (failure: unknown) => {
    if (!axios.isAxiosError(failure) || !failure.config) throw toApiError(failure)
    const attempt = failure.config as Attempt
    const expired = failure.response?.status === 401 && !attempt.retried && !attempt.skipRefresh
    if (!expired || !sessionSnapshot().accessToken) throw toApiError(failure)

    attempt.retried = true
    attempt.headers.Authorization = `Bearer ${await renewToken()}`
    return http.request(attempt)
  },
)

const unauthenticated: RequestOptions = { skipRefresh: true }

export interface Session {
  accessToken: string
  profile: UserProfile
}

function toSession(data: unknown): Session {
  const body = data as { accessToken: string; profile: unknown }
  return { accessToken: body.accessToken, profile: decode(UserProfileSchema, body.profile) }
}

const ATTEMPT = 'reservario.refresh-attempt'

/**
 * Names this use of the refresh token until its answer has arrived.
 *
 * The token works once. When a page is closed before the answer comes, the next load repeats
 * the same attempt and the server knows it for the same one, rather than for a stolen token.
 */
function attemptId(): string {
  try {
    const kept = localStorage.getItem(ATTEMPT)
    if (kept) return kept
    const fresh = crypto.randomUUID()
    localStorage.setItem(ATTEMPT, fresh)
    return fresh
  } catch {
    return crypto.randomUUID()
  }
}

function attemptSettled() {
  try {
    localStorage.removeItem(ATTEMPT)
  } catch {
    // Nothing was kept.
  }
}

/**
 * One refresh at a time: in this tab through the shared promise, and across tabs through a
 * lock, because they share the cookie. Two at once would spend the same token twice.
 */
let inFlight: Promise<Session> | null = null

function refresh(): Promise<Session> {
  inFlight ??= oneTabAtATime(async () => {
    try {
      const { data } = await http.post<unknown>('/auth/refresh', { attemptId: attemptId() }, unauthenticated)
      attemptSettled()
      return toSession(data)
    } catch (failure) {
      if (isStatus(failure, 401)) attemptSettled()
      throw failure
    }
  }).finally(() => {
    inFlight = null
  })
  return inFlight
}

const oneTabAtATime = async (work: () => Promise<Session>): Promise<Session> =>
  'locks' in navigator ? await navigator.locks.request('reservario-refresh', work) : work()

/** Only the server saying so ends a session. Not reaching it does not. */
export async function renewToken(): Promise<string> {
  try {
    const session = await refresh()
    useSession.getState().signedIn(session.accessToken, session.profile)
    return session.accessToken
  } catch (failure) {
    if (isStatus(failure, 401)) useSession.getState().signedOut()
    throw failure
  }
}

export const auth = {
  register: async (input: { email: string; password: string; displayName: string; phone?: string }) =>
    toSession((await http.post('/auth/register', input, unauthenticated)).data),

  login: async (input: { email: string; password: string }) =>
    toSession((await http.post('/auth/login', input, unauthenticated)).data),

  /** Picks up where the last page left off. Throws only when it could not find out. */
  async restore(): Promise<void> {
    if (!mayHaveSession()) return
    try {
      await renewToken()
    } catch (failure) {
      if (!isStatus(failure, 401)) throw failure
    }
  },

  logout: () => http.post('/auth/logout', {}, unauthenticated),
  logoutEverywhere: () => http.post('/auth/logout-everywhere'),
  forgotten: (email: string) => http.post('/auth/password/forgotten', { email }, unauthenticated),
  resetPassword: (token: string, newPassword: string) =>
    http.post('/auth/password/reset', { token, newPassword }, unauthenticated),
  changePassword: (currentPassword: string, newPassword: string) =>
    http.post('/auth/password/change', { currentPassword, newPassword }),
  updateProfile: (input: { displayName: string; phone: string }) => http.put('/auth/me', input),
  changeEmail: (newEmail: string, currentPassword: string) => http.post('/auth/email/change', { newEmail, currentPassword }),
  me: async () => decode(UserProfileSchema, (await http.get('/auth/me')).data),
  sendVerification: () => http.post('/auth/email/send-link'),
  verifyEmail: (token: string) => http.post('/auth/email/verify', { token }, unauthenticated),
}
