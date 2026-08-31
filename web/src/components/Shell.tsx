import type { ReactNode } from 'react'
import { Link, useLocation } from 'react-router-dom'
import { useTranslation } from 'react-i18next'
import { auth } from '@/api/client'
import { useSession } from '@/auth/session'
import { Button } from './ui'

/** The frame every screen sits in: who you are, and the way back out. */
export function Shell({ children }: { children: ReactNode }) {
  const { t } = useTranslation()
  const profile = useSession((s) => s.profile)
  const signedOut = useSession((s) => s.signedOut)
  const location = useLocation()

  const signOut = async () => {
    await auth.logout().catch(() => undefined)
    signedOut()
    window.location.assign('/')
  }

  return (
    <div style={{ minHeight: '100vh', display: 'flex', flexDirection: 'column' }}>
      <header
        style={{
          display: 'flex',
          alignItems: 'center',
          gap: 'var(--sp-4)',
          padding: 'var(--sp-3) var(--sp-4)',
          borderBottom: '1px solid var(--c-border)',
          background: 'var(--c-surface)',
        }}
      >
        <Link to="/" style={{ fontWeight: 700, textDecoration: 'none', color: 'var(--c-text)' }}>
          {t('app.name')}
        </Link>
        <nav style={{ marginLeft: 'auto', display: 'flex', gap: 'var(--sp-3)', alignItems: 'center' }}>
          {profile ? (
            <>
              <Link to="/moje-rezervacije" style={{ color: 'var(--c-text-dim)' }}>
                {t('nav.myReservations')}
              </Link>
              <span style={{ color: 'var(--c-text-dim)' }}>{profile.displayName}</span>
              <Button onClick={() => void signOut()}>{t('nav.signOut')}</Button>
            </>
          ) : (
            <Link to="/prijava" state={{ from: location.pathname }}>
              {t('nav.signIn')}
            </Link>
          )}
        </nav>
      </header>
      <main style={{ flex: 1 }}>{children}</main>
    </div>
  )
}
