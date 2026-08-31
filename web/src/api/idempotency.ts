import { useRef, useCallback } from 'react'

/**
 * One key per user action, not per HTTP attempt.
 *
 * This is the distinction the previous project got wrong: it generated the key inside the
 * request helper, so a retry carried a *new* key and the server treated it as a second
 * booking. The key identifies "the guest pressed Confirm this once", so it is created when
 * the action begins and reused for every attempt at it — including the automatic retry
 * after a token refresh — and thrown away only once the action succeeds.
 */
export function newIdempotencyKey(): string {
  return crypto.randomUUID()
}

export interface ActionKey {
  /** The key for the attempt in progress, creating one if the action is starting. */
  current(): string
  /** Called after success, so the next press of the button is a new action. */
  done(): void
}

export function useActionKey(): ActionKey {
  const key = useRef<string | null>(null)
  const current = useCallback(() => (key.current ??= newIdempotencyKey()), [])
  const done = useCallback(() => {
    key.current = null
  }, [])
  return { current, done }
}

/** The header, ready to spread into a request config. */
export function idempotent(key: string) {
  return { headers: { 'Idempotency-Key': key } }
}
