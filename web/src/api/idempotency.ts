import { useCallback, useRef } from 'react'
import { ApiError } from './problem'

/** The header that lets the server recognise a repeated attempt at the same thing. */
export const idempotent = (key: string) => ({ headers: { 'Idempotency-Key': key } })

/** After a refusal the person changes something, which makes the next press a new action. */
const isRefusal = (failure: unknown) =>
  failure instanceof ApiError && failure.status >= 400 && failure.status < 500 && failure.code !== 'IN_PROGRESS'

/**
 * One key for one press of a button.
 *
 * When an answer is lost on the way, pressing again repeats the same action with the same
 * key, so a table is not booked and a bill is not paid twice.
 */
export function useActionKey() {
  const key = useRef<string | null>(null)
  return useCallback(async <T>(action: (key: string) => Promise<T>): Promise<T> => {
    key.current ??= crypto.randomUUID()
    try {
      const result = await action(key.current)
      key.current = null
      return result
    } catch (failure) {
      if (isRefusal(failure)) key.current = null
      throw failure
    }
  }, [])
}
