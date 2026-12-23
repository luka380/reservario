import { useTranslation } from 'react-i18next'
import { Field } from '@/components/ui'

/** The same limits as identity-service's PasswordPolicy, so that nobody learns of them by being refused. */
const SHORTEST = 10
const LONGEST = 128

export function NewPasswordInput({
  label,
  value,
  onChange,
}: {
  label: string
  value: string
  onChange: (event: React.ChangeEvent<HTMLInputElement>) => void
}) {
  const { t } = useTranslation()
  return (
    <Field label={label} hint={t('auth.passwordHint', { count: SHORTEST })}>
      <input className="input" type="password" required minLength={SHORTEST} maxLength={LONGEST} autoComplete="new-password" value={value} onChange={onChange} />
    </Field>
  )
}
