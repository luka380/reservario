import { useLocation, useNavigate } from 'react-router-dom'
import { useQueryClient } from '@tanstack/react-query'
import type { Session } from '@/api/client'
import { restaurants } from '@/api/restaurants'
import { useSession } from '@/auth/session'
import { homeAt, onlyOne, worksSomewhere } from '@/auth/workplace'

/**
 * Where to go once signed in: back to the page that asked for it, and otherwise somebody who
 * works at a restaurant goes to work and a guest to the front page.
 */
export function useSignedIn() {
  const navigate = useNavigate()
  const queryClient = useQueryClient()
  const from = useCameFrom()

  return async (session: Session) => {
    let destination = from ?? '/'
    useSession.getState().signedIn(session.accessToken, session.profile)
    if (!from && worksSomewhere(session.profile)) {
      try {
        const mine = await queryClient.fetchQuery({
          queryKey: ['my-restaurants', session.profile.id?.value],
          queryFn: restaurants.mine,
        })
        const only = onlyOne(mine.restaurants)
        destination = only ? homeAt(session.profile, only) : '/moji-restorani'
      } catch {
        // Signed in all the same. The front page has a link to the restaurants too.
      }
    }
    void navigate(destination, { replace: true })
  }
}

/** The page that sent somebody here to sign in. The front page did not send anybody. */
export function useCameFrom(): string | undefined {
  const from = (useLocation().state as { from?: string } | null)?.from
  return from && from !== '/' ? from : undefined
}
