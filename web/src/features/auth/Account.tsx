import { useState } from 'react'
import { useNavigate } from 'react-router-dom'
import { useTranslation } from 'react-i18next'
import { useMutation } from '@tanstack/react-query'
import { auth, renewToken } from '@/api/client'
import type { UserProfile } from '@/api/gen/reservario/identity/v1/identity_service_pb.js'
import { useSession } from '@/auth/session'
import { Badge, Button, ErrorNotice, Field, Page, Panel } from '@/components/ui'
import { useDraft } from '@/lib/useDraft'
import { NewPasswordInput } from './NewPasswordInput'

export default function Account() {
  const { t } = useTranslation()
  const navigate = useNavigate()
  const profile = useSession((s) => s.profile)
  const everywhere = useMutation({
    mutationFn: auth.logoutEverywhere,
    onSuccess: () => {
      useSession.getState().signedOut()
      void navigate('/prijava')
    },
  })
  if (!profile) return null

  return (
    <Page width="narrow" title={t('account.title')}>
      <Details profile={profile} />
      <ChangeEmail profile={profile} />
      <ChangePassword />
      <Panel title={t('account.sessions')}>
        <p className="dim">{t('account.sessionsHint')}</p>
        <ErrorNotice error={everywhere.error} />
        <Button variant="danger" disabled={everywhere.isPending} onClick={() => everywhere.mutate()}>
          {t('account.signOutEverywhere')}
        </Button>
      </Panel>
    </Page>
  )
}

function Details({ profile }: { profile: UserProfile }) {
  const { t } = useTranslation()
  const [form, setForm] = useDraft({ displayName: profile.displayName, phone: profile.phone })
  const save = useMutation({
    mutationFn: async () => {
      await auth.updateProfile(form)
      // The token carries the name that staff see beside what this person does.
      await renewToken()
    },
  })
  return (
    <Panel title={t('account.details')}>
      <form
        onSubmit={(event) => {
          event.preventDefault()
          save.mutate()
        }}
      >
        <Field label={t('auth.displayName')}>
          <input className="input" required maxLength={120} autoComplete="name" value={form.displayName} onChange={(e) => setForm({ ...form, displayName: e.target.value })} />
        </Field>
        <Field label={t('booking.phone')} hint={t('account.phoneHint')}>
          <input className="input" type="tel" maxLength={30} autoComplete="tel" value={form.phone} onChange={(e) => setForm({ ...form, phone: e.target.value })} />
        </Field>
        <ErrorNotice error={save.error} />
        {save.isSuccess && (
          <p role="status" className="ok">
            {t('app.saved')}
          </p>
        )}
        <Button type="submit" variant="primary" disabled={save.isPending}>
          {t('app.save')}
        </Button>
      </form>
    </Panel>
  )
}

/** The account keeps its address until the link sent to the new one is opened. */
function ChangeEmail({ profile }: { profile: UserProfile }) {
  const { t } = useTranslation()
  const [form, setForm] = useState({ email: '', password: '' })
  const change = useMutation({
    mutationFn: ({ email, password }: typeof form) => auth.changeEmail(email, password),
    onSuccess: () => setForm({ email: '', password: '' }),
  })
  return (
    <Panel title={t('auth.email')}>
      <p className="row">
        {profile.email}
        <Badge tone={profile.emailVerified ? 'ok' : 'warn'}>{t(profile.emailVerified ? 'account.verified' : 'account.notVerified')}</Badge>
      </p>
      <form
        onSubmit={(event) => {
          event.preventDefault()
          change.mutate(form)
        }}
      >
        <Field label={t('account.newEmail')} hint={t('account.newEmailHint')}>
          <input className="input" type="email" required maxLength={254} autoComplete="email" value={form.email} onChange={(e) => setForm({ ...form, email: e.target.value })} />
        </Field>
        <Field label={t('account.passwordToConfirm')}>
          <input className="input" type="password" required autoComplete="current-password" value={form.password} onChange={(e) => setForm({ ...form, password: e.target.value })} />
        </Field>
        <ErrorNotice error={change.error} />
        {change.isSuccess && (
          <p role="status" className="ok">
            {t('account.emailSent', { email: change.variables.email })}
          </p>
        )}
        <Button type="submit" variant="primary" disabled={change.isPending}>
          {t('account.changeEmail')}
        </Button>
      </form>
    </Panel>
  )
}

function ChangePassword() {
  const { t } = useTranslation()
  const [form, setForm] = useState({ current: '', next: '' })
  const change = useMutation({
    mutationFn: async () => {
      await auth.changePassword(form.current, form.next)
      // Every token given out so far is worth nothing now, this page's own included.
      await renewToken()
    },
    onSuccess: () => setForm({ current: '', next: '' }),
  })
  return (
    <Panel title={t('account.changePassword')}>
      <form
        onSubmit={(event) => {
          event.preventDefault()
          change.mutate()
        }}
      >
        <Field label={t('account.currentPassword')}>
          <input className="input" type="password" required autoComplete="current-password" value={form.current} onChange={(e) => setForm({ ...form, current: e.target.value })} />
        </Field>
        <NewPasswordInput label={t('auth.newPassword')} value={form.next} onChange={(e) => setForm({ ...form, next: e.target.value })} />
        <ErrorNotice error={change.error} />
        {change.isSuccess && (
          <p role="status" className="ok">
            {t('account.passwordChanged')}
          </p>
        )}
        <Button type="submit" variant="primary" disabled={change.isPending}>
          {t('account.changePassword')}
        </Button>
      </form>
    </Panel>
  )
}
