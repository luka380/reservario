import { create } from 'zustand'
import type { UserProfile } from '@/api/gen/reservario/identity/v1/identity_service_pb.js'

/**
 * Who is signed in.
 *
 * The access token lives in memory only, so a script injected into the page has nothing to
 * take away with it. Surviving a reload is the refresh cookie's job, which no script can read.
 */
interface SessionState {
  accessToken: string | null
  profile: UserProfile | null
  signedIn: (accessToken: string, profile: UserProfile) => void
  signedOut: () => void
}

const HINT = 'reservario.signed-in'

/** The hint says only that there is probably a cookie worth trying; it carries nothing. */
export const mayHaveSession = (): boolean => {
  try {
    return localStorage.getItem(HINT) !== null
  } catch {
    return true
  }
}

function remember(signedIn: boolean) {
  try {
    if (signedIn) localStorage.setItem(HINT, '1')
    else localStorage.removeItem(HINT)
  } catch {
    // Without storage every load asks the server, which works too.
  }
}

export const useSession = create<SessionState>((set) => ({
  accessToken: null,
  profile: null,
  signedIn: (accessToken, profile) => {
    remember(true)
    set({ accessToken, profile })
  },
  signedOut: () => {
    remember(false)
    set({ accessToken: null, profile: null })
  },
}))

export const sessionSnapshot = () => useSession.getState()

/** Signing out in one tab signs out the others. */
export function followOtherTabs(): () => void {
  const listener = (event: StorageEvent) => {
    if (event.key === HINT && event.newValue === null) useSession.setState({ accessToken: null, profile: null })
  }
  window.addEventListener('storage', listener)
  return () => window.removeEventListener('storage', listener)
}
