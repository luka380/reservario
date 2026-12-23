import { useLocation } from 'react-router-dom'
import { useTranslation } from 'react-i18next'
import { useQuery } from '@tanstack/react-query'
import { auth, renewToken } from '@/api/client'
import { sessionSnapshot } from '@/auth/session'
import { ButtonLink, Empty, Loaded, Page, Panel } from '@/components/ui'

/** Opened from the link in the email. */
export default function VerifyEmail() {
  const { t } = useTranslation()
  const token = useLocation().hash.slice(1)
  const verified = useQuery({
    queryKey: ['verified-email', token],
    enabled: token !== '',
    // The link works once, so it is followed once.
    retry: false,
    staleTime: Infinity,
    queryFn: async () => {
      await auth.verifyEmail(token)
      // The token says whether the address is confirmed, so a new one is needed to say it is.
      if (sessionSnapshot().accessToken) await renewToken().catch(() => undefined)
      return true
    },
  })
  return (
    <Page width="narrow">
      {token === '' ? (
        <Empty title={t('auth.noToken')} />
      ) : (
        <Panel title={t('auth.verifyEmail')}>
          <Loaded query={verified}>
            {() => (
              <div role="status" className="stack">
                <p className="flush">{t('auth.emailVerified')}</p>
                <ButtonLink to="/" variant="primary">
                  {t('app.next')}
                </ButtonLink>
              </div>
            )}
          </Loaded>
        </Panel>
      )}
    </Page>
  )
}
