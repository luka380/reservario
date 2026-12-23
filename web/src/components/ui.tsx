import type { ReactNode, ButtonHTMLAttributes } from 'react'
import { useTranslation } from 'react-i18next'
import { ApiError } from '@/api/problem'

export function Spinner({ label }: { label?: string }) {
  const { t } = useTranslation()
  return (
    <div role="status" style={{ padding: 'var(--sp-5)', color: 'var(--c-text-dim)' }}>
      {label ?? t('app.loading')}
    </div>
  )
}

/**
 * A failure, said in Serbian, with the code the logs can be searched by.
 *
 * The message comes from the catalogue keyed on the domain code rather than from the
 * server's `detail`, so the wording is ours and translatable; `detail` is shown underneath
 * when it adds something, because a server that took the trouble to explain usually has.
 */
export function ErrorNotice({ error, onRetry }: { error: unknown; onRetry?: () => void }) {
  const { t } = useTranslation()
  const api = error instanceof ApiError ? error : null
  const code = api?.code ?? 'UNKNOWN'
  const known = t(`errors.${code}`, { defaultValue: '' })

  return (
    <div
      role="alert"
      style={{
        border: '1px solid var(--c-border)',
        borderLeft: '4px solid var(--c-danger)',
        borderRadius: 'var(--radius)',
        padding: 'var(--sp-4)',
        background: 'var(--c-surface-2)',
        marginBottom: 'var(--sp-3)',
      }}
    >
      <strong>{known || t('errors.UNKNOWN')}</strong>
      {api?.problem.detail && api.problem.detail !== known && (
        <p style={{ margin: 'var(--sp-2) 0 0', color: 'var(--c-text-dim)' }}>
          {api.problem.detail}
        </p>
      )}
      {api?.correlationId && (
        <p style={{ margin: 'var(--sp-2) 0 0', fontSize: 'var(--fs-sm)', color: 'var(--c-text-dim)' }}>
          {t('errors.correlation', { id: api.correlationId })}
        </p>
      )}
      {onRetry && (
        <button type="button" onClick={onRetry} style={{ marginTop: 'var(--sp-3)' }}>
          {t('app.retry')}
        </button>
      )}
    </div>
  )
}

type ButtonProps = ButtonHTMLAttributes<HTMLButtonElement> & {
  variant?: 'primary' | 'ghost' | 'danger'
  /**
   * Why the button is unavailable.
   *
   * Present means disabled *and* explained. A server who cannot void a line should see the
   * action greyed out with the reason, not find it missing and wonder where it went — the
   * point is for them to know to ask a manager.
   */
  disabledReason?: string
}

export function Button({ variant = 'ghost', disabledReason, children, ...rest }: ButtonProps) {
  const disabled = rest.disabled || Boolean(disabledReason)
  const palette = {
    primary: {
      background: 'var(--c-accent)',
      color: 'var(--c-accent-text)',
      border: '1px solid transparent',
      boxShadow: 'var(--shadow-sm)',
    },
    ghost: {
      background: 'var(--c-surface)',
      color: 'var(--c-text)',
      border: '1px solid var(--c-border)',
      boxShadow: 'none',
    },
    danger: {
      background: 'transparent',
      color: 'var(--c-danger)',
      border: '1px solid var(--c-danger)',
      boxShadow: 'none',
    },
  }[variant]

  return (
    <button
      {...rest}
      disabled={disabled}
      title={disabledReason ?? rest.title}
      aria-disabled={disabled}
      style={{
        ...palette,
        display: 'inline-flex',
        alignItems: 'center',
        justifyContent: 'center',
        gap: 'var(--sp-2)',
        minHeight: 'var(--tap)',
        padding: '0 var(--sp-4)',
        borderRadius: 'var(--radius)',
        fontWeight: variant === 'primary' ? 600 : 500,
        cursor: disabled ? 'not-allowed' : 'pointer',
        opacity: disabled ? 0.5 : 1,
        transition: `background var(--fast) var(--ease), border-color var(--fast) var(--ease)`,
        ...rest.style,
      }}
    >
      {children}
    </button>
  )
}

export function Panel({ title, actions, children }: { title?: ReactNode; actions?: ReactNode; children: ReactNode }) {
  return (
    <section
      style={{
        background: 'var(--c-surface)',
        border: '1px solid var(--c-border)',
        borderRadius: 'var(--radius-lg)',
        padding: 'var(--sp-5)',
        boxShadow: 'var(--shadow-sm)',
      }}
    >
      {(title || actions) && (
        <header
          style={{
            display: 'flex',
            alignItems: 'center',
            justifyContent: 'space-between',
            gap: 'var(--sp-3)',
            marginBottom: 'var(--sp-3)',
          }}
        >
          {typeof title === 'string' ? (
            <h2 style={{ margin: 0, fontSize: 'var(--fs-lg)', fontWeight: 650 }}>{title}</h2>
          ) : (
            title
          )}
          {actions}
        </header>
      )}
      {children}
    </section>
  )
}

export function Field({ label, error, children }: { label: string; error?: string; children: ReactNode }) {
  return (
    <label style={{ display: 'block', marginBottom: 'var(--sp-3)' }}>
      <span style={{ display: 'block', marginBottom: 'var(--sp-1)', fontSize: 'var(--fs-sm)' }}>{label}</span>
      {children}
      {error && (
        <span role="alert" style={{ display: 'block', marginTop: 'var(--sp-1)', color: 'var(--c-danger)', fontSize: 'var(--fs-sm)' }}>
          {error}
        </span>
      )}
    </label>
  )
}

/** A dialog over the till: one question, answered or cancelled before anything else happens. */
export function Sheet({ label, children }: { label: string; children: ReactNode }) {
  return (
    <div
      role="dialog"
      aria-modal="true"
      aria-label={label}
      style={{
        position: 'fixed',
        inset: 0,
        background: 'rgb(0 0 0 / 35%)',
        display: 'flex',
        alignItems: 'center',
        justifyContent: 'center',
        padding: 'var(--sp-4)',
        zIndex: 10,
      }}
    >
      <div
        style={{
          background: 'var(--c-bg)',
          borderRadius: 'var(--radius-lg)',
          padding: 'var(--sp-5)',
          width: 'min(560px, 100%)',
          maxHeight: '90vh',
          overflow: 'auto',
          boxShadow: 'var(--shadow)',
        }}
      >
        {children}
      </div>
    </div>
  )
}

export const inputStyle = {
  width: '100%',
  minHeight: 'var(--tap)',
  padding: '0 var(--sp-3)',
  border: '1px solid var(--c-border-strong)',
  borderRadius: 'var(--radius)',
  background: 'var(--c-bg)',
  color: 'var(--c-text)',
}

/**
 * A screen with nothing on it yet, saying so.
 *
 * An empty list and a failed request look identical when both render as blank space, and
 * the person looking at it has no way to tell which they are waiting for.
 */
export function Empty({ title, hint }: { title: string; hint?: string }) {
  return (
    <div
      style={{
        padding: 'var(--sp-7) var(--sp-5)',
        textAlign: 'center',
        color: 'var(--c-text-dim)',
        border: '1px dashed var(--c-border)',
        borderRadius: 'var(--radius-lg)',
      }}
    >
      <p style={{ margin: 0, fontSize: 'var(--fs-lg)', color: 'var(--c-text)' }}>{title}</p>
      {hint && <p style={{ margin: 'var(--sp-2) 0 0' }}>{hint}</p>}
    </div>
  )
}
