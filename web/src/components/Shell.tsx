import { useEffect, useState, type ReactNode } from 'react'
import { NavLink, Link, useLocation, matchPath } from 'react-router-dom'
import { useTranslation } from 'react-i18next'
import { useMutation, useQuery } from '@tanstack/react-query'
import { auth, renewToken } from '@/api/client'
import { restaurants } from '@/api/restaurants'
import { useSession } from '@/auth/session'
import { homeAt, worksSomewhere } from '@/auth/workplace'
import { chooseLanguage, language } from '@/i18n'
import { chooseTheme, useTheme } from '@/styles/useTheme'
import { NotificationBell } from './NotificationBell'
import { Button, ErrorNotice } from './ui'

/** The frame around every page: where you can go, and who you are. */
export function Shell({ children }: { children: ReactNode }) {
  const { t } = useTranslation()
  const { pathname } = useLocation()
  const dark = useTheme()
  const profile = useSession((s) => s.profile)
  // Which page the menu was opened on, so that following a link closes it.
  const [openedOn, setOpenedOn] = useState<string | null>(null)
  const open = openedOn === pathname

  useEffect(() => {
    window.scrollTo(0, 0)
  }, [pathname])

  return (
    <div className="shell">
      <header className="topbar">
        <Link to="/" className="topbar__brand">
          {t('app.name')}
        </Link>
        <nav aria-label={t('nav.main')} className={`topbar__links${open ? ' topbar__links--open' : ''}`}>
          {worksSomewhere(profile) && <WorkLinks />}
          <NavLink to={profile ? '/moje-rezervacije' : '/rezervacija'}>
            {t(profile ? 'nav.myReservations' : 'nav.findBooking')}
          </NavLink>
          {profile ? (
            <>
              <NavLink to="/nalog">{profile.displayName}</NavLink>
              <SignOut />
            </>
          ) : (
            <NavLink to="/prijava" state={{ from: pathname }}>
              {t('nav.signIn')}
            </NavLink>
          )}
        </nav>
        <div className="topbar__tools">
          <Button
            variant="quiet"
            aria-label={t('app.language')}
            title={t('app.language')}
            onClick={() => chooseLanguage(language() === 'sr' ? 'en' : 'sr')}
          >
            {language() === 'sr' ? 'EN' : 'SR'}
          </Button>
          <Button className="button--round" aria-label={t(dark ? 'app.themeLight' : 'app.themeDark')} onClick={() => chooseTheme(!dark)}>
            {dark ? '☀' : '☾'}
          </Button>
          {profile && <NotificationBell />}
          <Button className="topbar__menu" aria-expanded={open} onClick={() => setOpenedOn(open ? null : pathname)}>
            {t('nav.menu')}
          </Button>
        </div>
      </header>
      {profile && !profile.emailVerified && <VerifyReminder />}
      <main className="grow">{children}</main>
    </div>
  )
}

/** Into the restaurant in the address, or the only one this account works at, or a list of them. */
function WorkLinks() {
  const { t } = useTranslation()
  const { pathname } = useLocation()
  const profile = useSession((s) => s.profile)
  const mine = useQuery({ queryKey: ['my-restaurants', profile?.id?.value], staleTime: 60_000, queryFn: restaurants.mine })
  const inAddress = ['/sala/:slug/*', '/uprava/:slug/*'].map((path) => matchPath(path, pathname)?.params.slug).find(Boolean)

  const list = mine.data?.restaurants ?? []
  const current = list.find((restaurant) => restaurant.slug === inAddress) ?? (list.length === 1 ? list[0] : undefined)
  const runsIt = current && homeAt(profile, current).startsWith('/uprava')

  return (
    <>
      {current && <NavLink to={`/sala/${current.slug}`}>{t('nav.sala')}</NavLink>}
      {current && runsIt && <NavLink to={`/uprava/${current.slug}`}>{t('nav.uprava')}</NavLink>}
      <NavLink to="/moje-smene">{t('nav.myShifts')}</NavLink>
      {list.length !== 1 && <NavLink to="/moji-restorani">{t('nav.myRestaurants')}</NavLink>}
    </>
  )
}

function SignOut() {
  const { t } = useTranslation()
  const signOut = useMutation({
    mutationFn: auth.logout,
    // The session ends here even when the server cannot be told.
    onSettled: () => {
      useSession.getState().signedOut()
      window.location.assign('/')
    },
  })
  return (
    <Button variant="quiet" disabled={signOut.isPending} onClick={() => signOut.mutate()}>
      {t('nav.signOut')}
    </Button>
  )
}

function VerifyReminder() {
  const { t } = useTranslation()
  const sendLink = useMutation({ mutationFn: auth.sendVerification })
  // The link often opens in another browser, so coming back here is the moment to ask.
  const me = useQuery({ queryKey: ['me'], queryFn: auth.me, staleTime: 0, refetchOnWindowFocus: 'always' })
  const verified = me.data?.emailVerified
  useEffect(() => {
    // Whether an address is confirmed is written in the token.
    if (verified) void renewToken().catch(() => undefined)
  }, [verified])
  return (
    <div className="page no-print">
      <div className="notice notice--warn">
        <div className="row row--between">
          <span>{sendLink.isSuccess ? t('auth.verificationSent') : t('auth.notVerified')}</span>
          {!sendLink.isSuccess && (
            <Button small disabled={sendLink.isPending} onClick={() => sendLink.mutate()}>
              {t('auth.sendVerification')}
            </Button>
          )}
        </div>
        <ErrorNotice error={sendLink.error} />
      </div>
    </div>
  )
}
