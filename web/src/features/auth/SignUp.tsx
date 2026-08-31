import { useState } from 'react'
import { Link, useNavigate } from 'react-router-dom'
import { useTranslation } from 'react-i18next'
import { auth } from '@/api/client'
import { toApiError } from '@/api/problem'
import { useSession } from '@/auth/session'
import { Button, ErrorNotice, Field, Panel, inputStyle } from '@/components/ui'

const MIN_PASSWORD = 12

export default function SignUp() {
  const { t } = useTranslation()
  const navigate = useNavigate()
  const signedIn = useSession((s) => s.signedIn)
  const [form, setForm] = useState({ email: '', password: '', displayName: '', phone: '' })
  const [error, setError] = useState<unknown>(null)
  const [busy, setBusy] = useState(false)

  // Checked here as a courtesy so the person is not told by a round trip; identity-service
  // applies the real policy, which is the one that counts.
  const passwordProblem = form.password.length > 0 && form.password.length < MIN_PASSWORD

  const submit = async (event: React.FormEvent) => {
    event.preventDefault()
    if (passwordProblem) return
    setBusy(true)
    setError(null)
    try {
      const session = await auth.register(form)
      signedIn(session.accessToken, session.profile)
      void navigate('/', { replace: true })
    } catch (failure) {
      setError(toApiError(failure))
    } finally {
      setBusy(false)
    }
  }

  const set = (key: keyof typeof form) => (e: React.ChangeEvent<HTMLInputElement>) =>
    setForm((f) => ({ ...f, [key]: e.target.value }))

  return (
    <div style={{ maxWidth: 420, margin: '0 auto', padding: 'var(--sp-5)' }}>
      <Panel title={t('auth.signUp')}>
        <form onSubmit={(e) => void submit(e)}>
          <Field label={t('auth.displayName')}>
            <input required autoComplete="name" value={form.displayName} onChange={set('displayName')} style={inputStyle} />
          </Field>
          <Field label={t('auth.email')}>
            <input type="email" required autoComplete="email" value={form.email} onChange={set('email')} style={inputStyle} />
          </Field>
          <Field label={t('auth.phone')}>
            <input type="tel" autoComplete="tel" value={form.phone} onChange={set('phone')} style={inputStyle} />
          </Field>
          <Field label={t('auth.password')} error={passwordProblem ? t('auth.passwordTooShort') : undefined}>
            <input
              type="password"
              required
              autoComplete="new-password"
              minLength={MIN_PASSWORD}
              value={form.password}
              onChange={set('password')}
              style={inputStyle}
            />
          </Field>
          {error != null && <ErrorNotice error={error} />}
          <Button type="submit" variant="primary" disabled={busy} style={{ width: '100%', marginTop: 'var(--sp-3)' }}>
            {t('auth.signUp')}
          </Button>
        </form>
        <p style={{ marginTop: 'var(--sp-4)', color: 'var(--c-text-dim)' }}>
          {t('auth.haveAccount')} <Link to="/prijava">{t('auth.signIn')}</Link>
        </p>
      </Panel>
    </div>
  )
}
