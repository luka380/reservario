import { useState } from 'react'
import { Link } from 'react-router-dom'
import { useTranslation } from 'react-i18next'
import { useMutation } from '@tanstack/react-query'
import { auth } from '@/api/client'
import { Button, ErrorNotice, Field, Page, Panel } from '@/components/ui'
import { useCameFrom, useSignedIn } from './after'
import { NewPasswordInput } from './NewPasswordInput'

export default function SignUp() {
  const { t } = useTranslation()
  const from = useCameFrom()
  const signedIn = useSignedIn()
  const [form, setForm] = useState({ displayName: '', email: '', phone: '', password: '' })
  const set = (name: keyof typeof form) => (event: React.ChangeEvent<HTMLInputElement>) =>
    setForm({ ...form, [name]: event.target.value })
  const signUp = useMutation({ mutationFn: () => auth.register(form), onSuccess: signedIn })

  return (
    <Page width="narrow">
      <Panel title={t('auth.signUp')}>
        <form
          onSubmit={(event) => {
            event.preventDefault()
            signUp.mutate()
          }}
        >
          <Field label={t('auth.displayName')}>
            <input className="input" required maxLength={120} autoComplete="name" value={form.displayName} onChange={set('displayName')} />
          </Field>
          <Field label={t('auth.email')} hint={t('auth.emailHint')}>
            <input className="input" type="email" required maxLength={254} autoComplete="username" value={form.email} onChange={set('email')} />
          </Field>
          <Field label={t('auth.phone')}>
            <input className="input" type="tel" maxLength={30} autoComplete="tel" value={form.phone} onChange={set('phone')} />
          </Field>
          <NewPasswordInput label={t('auth.password')} value={form.password} onChange={set('password')} />
          <ErrorNotice error={signUp.error} />
          <Button type="submit" variant="primary" full disabled={signUp.isPending}>
            {t(signUp.isPending ? 'app.sending' : 'auth.signUp')}
          </Button>
        </form>
        <p>
          <Link to="/prijava" state={{ from }}>
            {t('auth.haveAccount')}
          </Link>
        </p>
      </Panel>
    </Page>
  )
}
