import { useState } from 'react'
import { Link, useLocation, useNavigate } from 'react-router-dom'
import { useTranslation } from 'react-i18next'
import { auth } from '@/api/client'
import { toApiError } from '@/api/problem'
import { useSession } from '@/auth/session'
import { Button, ErrorNotice, Field, Panel, inputStyle } from '@/components/ui'

export default function SignIn() {
  const { t } = useTranslation()
  const navigate = useNavigate()
  const location = useLocation()
  const signedIn = useSession((s) => s.signedIn)
  const [email, setEmail] = useState('')
  const [password, setPassword] = useState('')
  const [error, setError] = useState<unknown>(null)
  const [busy, setBusy] = useState(false)

  const submit = async (event: React.FormEvent) => {
    event.preventDefault()
    setBusy(true)
    setError(null)
    try {
      const session = await auth.login({ email, password })
      signedIn(session.accessToken, session.profile)
      const from = (location.state as { from?: string } | null)?.from
      void navigate(from && from !== '/prijava' ? from : '/', { replace: true })
    } catch (failure) {
      setError(toApiError(failure))
    } finally {
      setBusy(false)
    }
  }

  return (
    <div style={{ maxWidth: 420, margin: '0 auto', padding: 'var(--sp-5)' }}>
      <Panel title={t('auth.signIn')}>
        <form onSubmit={(e) => void submit(e)}>
          <Field label={t('auth.email')}>
            <input
              type="email"
              required
              autoComplete="email"
              value={email}
              onChange={(e) => setEmail(e.target.value)}
              style={inputStyle}
            />
          </Field>
          <Field label={t('auth.password')}>
            <input
              type="password"
              required
              autoComplete="current-password"
              value={password}
              onChange={(e) => setPassword(e.target.value)}
              style={inputStyle}
            />
          </Field>
          {error != null && <ErrorNotice error={error} />}
          <Button type="submit" variant="primary" disabled={busy} style={{ width: '100%', marginTop: 'var(--sp-3)' }}>
            {busy ? t('auth.signingIn') : t('auth.signIn')}
          </Button>
        </form>
        <p style={{ marginTop: 'var(--sp-4)', color: 'var(--c-text-dim)' }}>
          {t('auth.noAccount')} <Link to="/registracija">{t('auth.signUp')}</Link>
        </p>
      </Panel>
    </div>
  )
}
