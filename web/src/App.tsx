import { useEffect, useState } from 'react'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { BrowserRouter } from 'react-router-dom'
import { auth, setSessionLostHandler } from '@/api/client'
import { useSession } from '@/auth/session'
import { AppRoutes } from '@/routes/AppRoutes'
import { Shell } from '@/components/Shell'
import { Spinner } from '@/components/ui'

const queryClient = new QueryClient({
  defaultOptions: {
    queries: {
      // Staff screens are kept fresh by the live stream, so polling on window focus would
      // be duplicated work; a guest browsing gets fresh data on navigation anyway.
      refetchOnWindowFocus: false,
      retry: (failureCount, error) => {
        const status = (error as { status?: number }).status ?? 0
        // Retrying a 4xx repeats a mistake; retrying a 5xx or a dropped connection helps.
        if (status >= 400 && status < 500) return false
        return failureCount < 2
      },
      staleTime: 15_000,
    },
  },
})

export function App() {
  return (
    <QueryClientProvider client={queryClient}>
      <BrowserRouter>
        <SessionBoot>
          <Shell>
            <AppRoutes />
          </Shell>
        </SessionBoot>
      </BrowserRouter>
    </QueryClientProvider>
  )
}

/**
 * Restores the session before the first screen renders.
 *
 * The access token lives in memory, so a page refresh starts with none. The refresh cookie
 * survives, and one call turns it back into a session. Rendering the app before that call
 * settles would flash the login screen at someone who is already signed in.
 */
function SessionBoot({ children }: { children: React.ReactNode }) {
  const [ready, setReady] = useState(false)
  const signedIn = useSession((s) => s.signedIn)
  const restoreSettled = useSession((s) => s.restoreSettled)

  useEffect(() => {
    let cancelled = false
    setSessionLostHandler(() => {
      queryClient.clear()
    })
    void auth.restore().then((session) => {
      if (cancelled) return
      if (session) signedIn(session.accessToken, session.profile)
      else restoreSettled()
      setReady(true)
    })
    return () => {
      cancelled = true
    }
  }, [signedIn, restoreSettled])

  return ready ? <>{children}</> : <Spinner />
}
