import { useState } from 'react'
import { Link, Navigate } from 'react-router-dom'
import { useTranslation } from 'react-i18next'
import { useMutation } from '@tanstack/react-query'
import { auth } from '@/api/client'
import { useSession } from '@/auth/session'
import { Button, ErrorNotice, Field, Page, Panel } from '@/components/ui'
import { useCameFrom, useSignedIn } from './after'

export default function SignIn() {
  const { t } = useTranslation()
  const from = useCameFrom()
  const signedIn = useSignedIn()
  const already = useSession((s) => s.accessToken !== null)
  const [form, setForm] = useState({ email: '', password: '' })
  const signIn = useMutation({ mutationFn: () => auth.login(form), onSuccess: signedIn })

  if (already && signIn.isIdle) return <Navigate to={from ?? '/'} replace />
  return (
    <Page width="narrow" title={t('auth.signIn')}>
      <Panel>
        <form
          onSubmit={(event) => {
            event.preventDefault()
            signIn.mutate()
          }}
        >
          <Field label={t('auth.email')}>
            <input className="input" type="email" required autoComplete="username" value={form.email} onChange={(e) => setForm({ ...form, email: e.target.value })} />
          </Field>
          <Field label={t('auth.password')}>
            <input className="input" type="password" required autoComplete="current-password" value={form.password} onChange={(e) => setForm({ ...form, password: e.target.value })} />
          </Field>
          <ErrorNotice error={signIn.error} />
          <Button type="submit" variant="primary" full disabled={signIn.isPending}>
            {t(signIn.isPending ? 'auth.signingIn' : 'auth.signIn')}
          </Button>
        </form>
        <p className="row row--between">
          <Link to="/registracija" state={{ from }}>
            {t('auth.noAccount')}
          </Link>
          <Link to="/zaboravljena-lozinka">{t('auth.forgotten')}</Link>
        </p>
      </Panel>
    </Page>
  )
}
