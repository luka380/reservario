import { useEffect, useState } from 'react'

/**
 * The current time, as a value that changes.
 *
 * Reading `Date.now()` during render looks harmless and is not: the result is only as fresh
 * as the last render, so a floor whose table states are derived from it goes quietly stale.
 * A table booked for 18:15 stays green past 18:00 until some unrelated query happens to
 * refetch — on the one screen where "is this table free right now" is the whole question.
 *
 * A ticking value makes time an input like any other. Thirty seconds is plenty: the states
 * it drives change on the scale of minutes.
 */
export function useNow(intervalMs = 30_000): number {
  const [now, setNow] = useState(() => Date.now())

  useEffect(() => {
    const timer = setInterval(() => setNow(Date.now()), intervalMs)
    return () => clearInterval(timer)
  }, [intervalMs])

  return now
}
