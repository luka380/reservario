import { useState } from 'react'
import { useTranslation } from 'react-i18next'
import { useMutation } from '@tanstack/react-query'
import { auth } from '@/api/client'
import { Button, ErrorNotice, Field, Page, Panel } from '@/components/ui'

export default function ForgottenPassword() {
  const { t } = useTranslation()
  const [email, setEmail] = useState('')
  const ask = useMutation({ mutationFn: () => auth.forgotten(email) })
  return (
    <Page width="narrow" title={t('auth.forgotten')}>
      <Panel>
        {ask.isSuccess ? (
          // The same whether there is such an account or not, so that nobody can find out here.
          <p role="status" className="flush">
            {t('auth.resetSent', { email })}
          </p>
        ) : (
          <form
            onSubmit={(event) => {
              event.preventDefault()
              ask.mutate()
            }}
          >
            <p className="dim">{t('auth.forgottenHint')}</p>
            <Field label={t('auth.email')}>
              <input className="input" type="email" required autoComplete="username" value={email} onChange={(e) => setEmail(e.target.value)} />
            </Field>
            <ErrorNotice error={ask.error} />
            <Button type="submit" variant="primary" full disabled={ask.isPending}>
              {t('auth.sendResetLink')}
            </Button>
          </form>
        )}
      </Panel>
    </Page>
  )
}
