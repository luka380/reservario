import { useState } from 'react'
import { useNavigate } from 'react-router-dom'
import { useTranslation } from 'react-i18next'
import { useMutation } from '@tanstack/react-query'
import { auth } from '@/api/client'
import { useSession } from '@/auth/session'
import { Badge, Button, ErrorNotice, Field, Page, Panel } from '@/components/ui'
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
      <Panel>
        <dl className="facts">
          <dt>{t('auth.displayName')}</dt>
          <dd>{profile.displayName}</dd>
          <dt>{t('auth.email')}</dt>
          <dd className="row">
            {profile.email}
            <Badge tone={profile.emailVerified ? 'ok' : 'warn'}>{t(profile.emailVerified ? 'account.verified' : 'account.notVerified')}</Badge>
          </dd>
          {profile.phone && (
            <>
              <dt>{t('booking.phone')}</dt>
              <dd>{profile.phone}</dd>
            </>
          )}
        </dl>
      </Panel>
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

function ChangePassword() {
  const { t } = useTranslation()
  const [form, setForm] = useState({ current: '', next: '' })
  const change = useMutation({
    mutationFn: () => auth.changePassword(form.current, form.next),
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
