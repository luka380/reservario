import { create } from 'zustand'
import type { UserProfile } from '@/api/gen/reservario/identity/v1/identity_service_pb.js'

/**
 * The signed-in session.
 *
 * The access token lives here and nowhere else — not in localStorage, not in a cookie the
 * page can read. A cross-site scripting bug can still act as the user while the tab is
 * open, but it cannot copy a credential out and use it tomorrow. Surviving a page refresh
 * is the refresh cookie's job, and that one the page cannot read at all.
 */
interface SessionState {
  accessToken: string | null
  profile: UserProfile | null
  /** Null until the first refresh attempt settles, so the app can wait rather than flash. */
  restored: boolean
  signedIn: (accessToken: string, profile: UserProfile) => void
  signedOut: () => void
  restoreSettled: () => void
}

export const useSession = create<SessionState>((set) => ({
  accessToken: null,
  profile: null,
  restored: false,
  signedIn: (accessToken, profile) => set({ accessToken, profile, restored: true }),
  signedOut: () => set({ accessToken: null, profile: null, restored: true }),
  restoreSettled: () => set({ restored: true }),
}))

/** Read outside React — the API client needs the token without a hook. */
export const sessionSnapshot = () => useSession.getState()
