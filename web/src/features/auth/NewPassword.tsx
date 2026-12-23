import { useState } from 'react'
import { useLocation } from 'react-router-dom'
import { useTranslation } from 'react-i18next'
import { useMutation } from '@tanstack/react-query'
import { auth } from '@/api/client'
import { useSession } from '@/auth/session'
import { Button, ButtonLink, Empty, ErrorNotice, Page, Panel } from '@/components/ui'
import { NewPasswordInput } from './NewPasswordInput'

/** Opened from the link in the email. The token is in the fragment, which browsers send to nobody. */
export default function NewPassword() {
  const { t } = useTranslation()
  const token = useLocation().hash.slice(1)
  const [password, setPassword] = useState('')
  const reset = useMutation({
    mutationFn: () => auth.resetPassword(token, password),
    // Every session of the account has just ended, this one included.
    onSuccess: () => useSession.getState().signedOut(),
  })

  return (
    <Page width="narrow">
      {!token && (
        <Empty title={t('auth.noToken')}>
          <ButtonLink to="/zaboravljena-lozinka">{t('auth.sendResetLink')}</ButtonLink>
        </Empty>
      )}
      {token && (
        <Panel title={t('auth.newPassword')}>
          {reset.isSuccess ? (
            <div role="status" className="stack">
              <p className="flush">{t('auth.passwordSet')}</p>
              <ButtonLink to="/prijava" variant="primary">
                {t('auth.signIn')}
              </ButtonLink>
            </div>
          ) : (
            <form
              onSubmit={(event) => {
                event.preventDefault()
                reset.mutate()
              }}
            >
              <NewPasswordInput label={t('auth.newPassword')} value={password} onChange={(e) => setPassword(e.target.value)} />
              <ErrorNotice error={reset.error} />
              <Button type="submit" variant="primary" full disabled={reset.isPending}>
                {t('auth.setPassword')}
              </Button>
            </form>
          )}
        </Panel>
      )}
    </Page>
  )
}
