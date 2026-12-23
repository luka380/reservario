import { useEffect, useState, type ReactNode } from 'react'
import { Link, useLocation } from 'react-router-dom'
import { useTranslation } from 'react-i18next'
import { auth } from '@/api/client'
import { useSession } from '@/auth/session'
import { chooseTheme, readChoice, useTheme } from '@/styles/useTheme'
import { NotificationBell } from './NotificationBell'
import { StaffLinks } from './StaffLinks'
import { Button } from './ui'

/** The frame every screen sits in: who you are, and the way back out. */
export function Shell({ children }: { children: ReactNode }) {
  const { t } = useTranslation()
  useTheme()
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
          padding: 'var(--sp-3) var(--sp-5)',
          borderBottom: '1px solid var(--c-border)',
          background: 'var(--c-surface)',
          boxShadow: 'var(--shadow-sm)',
          position: 'sticky',
          top: 0,
          zIndex: 5,
        }}
      >
        <Link
          to="/"
          style={{
            fontWeight: 700,
            fontSize: 'var(--fs-lg)',
            letterSpacing: '-0.02em',
            textDecoration: 'none',
            color: 'var(--c-text)',
          }}
        >
          {t('app.name')}
        </Link>
        <nav style={{ marginLeft: 'auto', display: 'flex', gap: 'var(--sp-3)', alignItems: 'center' }}>
          <ThemeToggle />
          {profile ? (
            <>
              <StaffLinks />
              <Link to="/moje-rezervacije" style={{ color: 'var(--c-text-dim)' }}>
                {t('nav.myReservations')}
              </Link>
              <NotificationBell />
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

/**
 * Lets someone override the area's default.
 *
 * A sun and a moon rather than words, because it sits in a header that already carries a
 * name and two links — but it is labelled for anyone who cannot see them.
 */
function ThemeToggle() {
  const { t } = useTranslation()
  const [dark, setDark] = useState(() => document.documentElement.classList.contains('dark'))

  useEffect(() => {
    const observer = new MutationObserver(() => setDark(document.documentElement.classList.contains('dark')))
    observer.observe(document.documentElement, { attributes: true, attributeFilter: ['class'] })
    return () => observer.disconnect()
  }, [])

  return (
    <button
      type="button"
      aria-label={t(dark ? 'app.themeLight' : 'app.themeDark')}
      title={t(dark ? 'app.themeLight' : 'app.themeDark')}
      onClick={() => {
        chooseTheme(!dark)
        setDark(!dark)
      }}
      style={{
        minWidth: 'var(--tap)',
        minHeight: 'var(--tap)',
        border: '1px solid var(--c-border)',
        borderRadius: 'var(--radius-pill)',
        background: 'transparent',
        cursor: 'pointer',
        fontSize: 16,
        lineHeight: 1,
      }}
    >
      {dark ? '☀' : '☾'}
      <span className="sr-only">{readChoice() === null ? '' : ' '}</span>
    </button>
  )
}
