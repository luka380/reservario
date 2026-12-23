import { useState } from 'react'
import { Link, useLocation, useNavigate } from 'react-router-dom'
import { useTranslation } from 'react-i18next'
import { auth } from '@/api/client'
import { toApiError } from '@/api/problem'
import { restaurants } from '@/api/endpoints'
import { useSession } from '@/auth/session'
import { homeAreaOf, workplaceOf } from '@/auth/workplace'
import { Button, ErrorNotice, Field, Panel, inputStyle } from '@/components/ui'
import type { UserProfile } from '@/api/gen/reservario/identity/v1/identity_service_pb.js'

/**
 * The first screen of a shift for somebody who works here, the landing page for a guest.
 *
 * Failing to look the restaurant up is not failing to sign in, so it falls back to the
 * landing page, where the header offers the same links.
 */
async function homeOf(profile: UserProfile): Promise<string> {
  const restaurantId = workplaceOf(profile)
  const area = restaurantId ? homeAreaOf(profile, restaurantId) : null
  if (!restaurantId || !area) return '/'
  try {
    return `/${area}/${(await restaurants.get(restaurantId)).slug}`
  } catch {
    return '/'
  }
}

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
      // Signing in from the landing page is not a request to go back to it.
      const askedFor = from && from !== '/prijava' && from !== '/' ? from : null
      void navigate(askedFor ?? (await homeOf(session.profile)), { replace: true })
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
