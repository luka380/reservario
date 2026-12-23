import { useEffect, type ReactNode } from 'react'
import { MutationCache, QueryClient, QueryClientProvider, useQuery } from '@tanstack/react-query'
import { BrowserRouter } from 'react-router-dom'
import { auth } from '@/api/client'
import { isStatus } from '@/api/problem'
import { followOtherTabs, useSession } from '@/auth/session'
import { AppRoutes } from '@/routes/AppRoutes'
import { Shell } from '@/components/Shell'
import { ErrorNotice, Page, Spinner } from '@/components/ui'

const queryClient = new QueryClient({
  defaultOptions: {
    queries: {
      // Asking again helps when the server is unwell, not when it has refused.
      retry: (failures, error) => failures < 2 && (isStatus(error, 0) || !isRefusal(error)),
      staleTime: 15_000,
    },
  },
  mutationCache: new MutationCache({
    // Somebody else changed it first, so what is on the screen is no longer true.
    onError: (error) => {
      if (isStatus(error, 409)) void queryClient.invalidateQueries()
    },
  }),
})

function isRefusal(error: unknown): boolean {
  const status = (error as { status?: number }).status ?? 0
  return status >= 400 && status < 500
}

export function App() {
  return (
    <QueryClientProvider client={queryClient}>
      <BrowserRouter>
        <SignedInAsBefore>
          <Shell>
            <AppRoutes />
          </Shell>
        </SignedInAsBefore>
      </BrowserRouter>
    </QueryClientProvider>
  )
}

/**
 * Finds out who is signed in before the first page is drawn. When the server cannot be
 * reached it says that, rather than showing a signed-in person the sign-in page.
 */
function SignedInAsBefore({ children }: { children: ReactNode }) {
  const restored = useQuery({
    queryKey: ['restored-session'],
    staleTime: Infinity,
    gcTime: Infinity,
    queryFn: () => auth.restore().then(() => true),
  })

  useEffect(followOtherTabs, [])
  useEffect(
    () =>
      useSession.subscribe((now, before) => {
        // Another person's answers are not this person's to see.
        if (before.profile && now.profile?.id?.value !== before.profile.id?.value) {
          queryClient.removeQueries({ predicate: (query) => query.queryKey[0] !== 'restored-session' })
        }
      }),
    [],
  )

  if (restored.isSuccess) return <>{children}</>
  if (restored.isError) {
    return (
      <Page width="narrow">
        <ErrorNotice error={restored.error} onRetry={() => void restored.refetch()} />
      </Page>
    )
  }
  return <Spinner />
}
