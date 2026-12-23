import { cloneElement, isValidElement, useEffect, useId, useRef, useState, type ButtonHTMLAttributes, type InputHTMLAttributes, type ReactNode } from 'react'
import { createPortal } from 'react-dom'
import { Link, type LinkProps } from 'react-router-dom'
import { useTranslation } from 'react-i18next'
import { messageOf, toApiError } from '@/api/problem'

const classes = (...names: (string | false | undefined)[]) => names.filter(Boolean).join(' ')

export function Spinner() {
  const { t } = useTranslation()
  return (
    <div role="status" className="spinner">
      {t('app.loading')}
    </div>
  )
}

/** What went wrong and, when it helps, a way to try again. The code is for finding it in the logs. */
export function ErrorNotice({ error, onRetry }: { error: unknown; onRetry?: () => void }) {
  const { t } = useTranslation()
  if (error == null) return null
  const api = toApiError(error)
  const ours = api.status === 0 || api.status >= 500

  return (
    <div role="alert" className="notice notice--error">
      <strong>{messageOf(api)}</strong>
      {ours && api.correlationId && <p className="small dim">{t('errors.correlation', { id: api.correlationId })}</p>}
      {onRetry && (
        <p>
          <Button small onClick={onRetry}>
            {t('app.retry')}
          </Button>
        </p>
      )}
    </div>
  )
}

interface Query<T> {
  data: T | undefined
  error: unknown
  refetch: () => unknown
}

/** One answer from the server: waiting for it, not getting it, or having it. */
export function Loaded<T>({ query, children }: { query: Query<T>; children: (data: T) => ReactNode }) {
  if (query.data !== undefined) return <>{children(query.data)}</>
  if (query.error != null) return <ErrorNotice error={query.error} onRetry={() => void query.refetch()} />
  return <Spinner />
}

interface ButtonLook {
  variant?: 'primary' | 'danger' | 'quiet'
  small?: boolean
  full?: boolean
}

const buttonClass = ({ variant, small, full }: ButtonLook, extra?: string) =>
  classes('button', variant && `button--${variant}`, small && 'button--small', full && 'button--full', extra)

interface ButtonProps extends ButtonHTMLAttributes<HTMLButtonElement>, ButtonLook {
  /** Why it cannot be pressed. Shown greyed out with the reason, so people know whom to ask. */
  disabledReason?: string | false
}

export function Button({ variant, small, full, disabledReason, className, children, ...rest }: ButtonProps) {
  const reason = useId()
  return (
    <button
      type="button"
      {...rest}
      className={buttonClass({ variant, small, full }, className)}
      disabled={rest.disabled || Boolean(disabledReason)}
      title={disabledReason || rest.title}
      aria-describedby={disabledReason ? reason : rest['aria-describedby']}
    >
      {children}
      {disabledReason && (
        <span id={reason} className="sr-only">
          {disabledReason}
        </span>
      )}
    </button>
  )
}

export function ButtonLink({ variant, small, full, className, ...rest }: LinkProps & ButtonLook) {
  return <Link {...rest} className={buttonClass({ variant, small, full }, className)} />
}

export function Page({
  title,
  subtitle,
  actions,
  width,
  children,
}: {
  title?: string
  subtitle?: ReactNode
  actions?: ReactNode
  width?: 'narrow' | 'wide'
  children: ReactNode
}) {
  return (
    <div className={classes('page', width && `page--${width}`)}>
      {title && (
        <header className="page__head">
          <div>
            <h1>{title}</h1>
            {subtitle && <p>{subtitle}</p>}
          </div>
          {actions && <div className="row">{actions}</div>}
        </header>
      )}
      {children}
    </div>
  )
}

export function Panel({ title, actions, children }: { title?: string; actions?: ReactNode; children: ReactNode }) {
  const heading = useId()
  return (
    <section className="panel" aria-labelledby={title ? heading : undefined}>
      {(title || actions) && (
        <header className="panel__head">
          {title && <h2 id={heading}>{title}</h2>}
          {actions && <div className="row">{actions}</div>}
        </header>
      )}
      {children}
    </section>
  )
}

export function Field({ label, hint, children }: { label: string; hint?: ReactNode; children: ReactNode }) {
  const hintId = useId()
  const input = hint && isValidElement<{ 'aria-describedby'?: string }>(children) ? cloneElement(children, { 'aria-describedby': hintId }) : children
  return (
    <div className="field">
      <label>
        <span className="field__label">{label}</span>
        {input}
      </label>
      {hint && (
        <span id={hintId} className="field__hint">
          {hint}
        </span>
      )}
    </div>
  )
}

export function Check({ label, checked, onChange }: { label: string; checked: boolean; onChange: (checked: boolean) => void }) {
  return (
    <label className="check">
      <input type="checkbox" checked={checked} onChange={(event) => onChange(event.target.checked)} />
      {label}
    </label>
  )
}

/** A whole number. What is typed stays as typed, so the field can be emptied on the way to another one. */
export function NumberInput({
  value,
  onChange,
  className = 'input',
  ...rest
}: Omit<InputHTMLAttributes<HTMLInputElement>, 'value' | 'onChange' | 'type'> & { value: number; onChange: (value: number) => void }) {
  const [text, setText] = useState(String(value))
  return (
    <input
      {...rest}
      className={className}
      type="number"
      value={Number(text) === value ? text : value}
      onChange={(event) => {
        setText(event.target.value)
        onChange(Number(event.target.value))
      }}
    />
  )
}

/** One question over the page. Escape and the background close it, and focus goes back where it was. */
export function Sheet({
  title,
  wide,
  onClose,
  children,
}: {
  title: string
  wide?: boolean
  onClose: () => void
  children: ReactNode
}) {
  const { t } = useTranslation()
  const sheet = useRef<HTMLDivElement>(null)
  const heading = useId()

  useEffect(() => {
    const before = document.activeElement
    if (!sheet.current?.contains(before)) {
      const first = sheet.current?.querySelector<HTMLElement>('input, select, textarea') ?? sheet.current
      first?.focus()
    }
    return () => {
      if (before instanceof HTMLElement) before.focus()
    }
  }, [])

  return createPortal(
    <div
      className="scrim"
      onPointerDown={(event) => {
        if (event.target === event.currentTarget) onClose()
      }}
      onKeyDown={(event) => {
        if (event.key === 'Escape') {
          event.stopPropagation()
          onClose()
        }
        if (event.key === 'Tab') keepInside(event, sheet.current)
      }}
    >
      <div ref={sheet} role="dialog" aria-modal="true" aria-labelledby={heading} tabIndex={-1} className={classes('sheet', wide && 'sheet--wide')}>
        <header className="sheet__head no-print">
          <h2 id={heading}>{title}</h2>
          <Button small variant="quiet" onClick={onClose}>
            {t('app.close')}
          </Button>
        </header>
        {children}
      </div>
    </div>,
    document.body,
  )
}

function keepInside(event: React.KeyboardEvent, sheet: HTMLElement | null) {
  const stops = [...(sheet?.querySelectorAll<HTMLElement>('a[href], button:not(:disabled), input, select, textarea') ?? [])]
  const first = stops[0]
  const last = stops.at(-1)
  if (!first || !last) return
  if (event.shiftKey && document.activeElement === first) {
    event.preventDefault()
    last.focus()
  } else if (!event.shiftKey && document.activeElement === last) {
    event.preventDefault()
    first.focus()
  }
}

/** Asks before something that cannot be taken back. */
export function Confirm({
  title,
  children,
  confirm,
  busy,
  error,
  onConfirm,
  onClose,
}: {
  title: string
  children?: ReactNode
  confirm: string
  busy: boolean
  error: unknown
  onConfirm: () => void
  onClose: () => void
}) {
  const { t } = useTranslation()
  return (
    <Sheet title={title} onClose={onClose}>
      <div className="stack">
        {children}
        <ErrorNotice error={error} />
        <div className="row row--end">
          <Button onClick={onClose}>{t('app.cancel')}</Button>
          <Button variant="danger" disabled={busy} onClick={onConfirm}>
            {confirm}
          </Button>
        </div>
      </div>
    </Sheet>
  )
}

export function Empty({ title, hint, children }: { title: string; hint?: string; children?: ReactNode }) {
  return (
    <div className="empty">
      <p className="empty__title">{title}</p>
      {hint && <p>{hint}</p>}
      {children}
    </div>
  )
}

export type Tone = 'ok' | 'info' | 'warn' | 'busy' | 'alert'

export const Badge = ({ tone, children }: { tone?: Tone; children: ReactNode }) => (
  <span className={classes('badge', tone && `badge--${tone}`)}>{children}</span>
)

export function Tabs<K extends string>({ label, tabs, value, onChange }: { label: string; tabs: [K, string][]; value: K; onChange: (tab: K) => void }) {
  return (
    <div className="tabs tabs--inner" role="tablist" aria-label={label}>
      {tabs.map(([key, name]) => (
        <button key={key} type="button" role="tab" aria-selected={key === value} onClick={() => onChange(key)}>
          {name}
        </button>
      ))}
    </div>
  )
}

/** A small whole number, with buttons big enough for a thumb. */
export function Stepper({ label, value, min = 1, max = 99, onChange }: { label: string; value: number; min?: number; max?: number; onChange: (value: number) => void }) {
  const { t } = useTranslation()
  return (
    <div className="stepper" role="group" aria-label={label}>
      <Button small aria-label={t('app.less')} disabled={value <= min} onClick={() => onChange(value - 1)}>
        −
      </Button>
      <output className="num strong">{value}</output>
      <Button small aria-label={t('app.more')} disabled={value >= max} onClick={() => onChange(value + 1)}>
        +
      </Button>
    </div>
  )
}
