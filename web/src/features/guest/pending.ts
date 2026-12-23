import type { Hold } from '@/api/booking'
import type { IsoDate } from '@/lib/dates'

/**
 * What a guest has begun and must not lose by reloading or signing in half way: the table
 * being held for them, and what proves that a booking they made is theirs.
 */
const HOLD = 'reservario.hold'
const PROOF = 'reservario.proof.'

export interface PendingHold extends Hold {
  restaurantId: string
  /** The evening it belongs to, which after midnight is not the date on the clock. */
  date: IsoDate
  partySize: number
  tableLabel: string
}

function read(key: string): string | null {
  try {
    return sessionStorage.getItem(key)
  } catch {
    return null
  }
}

function write(key: string, value: string | null) {
  try {
    if (value === null) sessionStorage.removeItem(key)
    else sessionStorage.setItem(key, value)
  } catch {
    // Storage may be off. The page then works as long as it is not reloaded.
  }
}

export function keptHold(restaurantId: string): PendingHold | null {
  const stored = read(HOLD)
  if (!stored) return null
  const hold = JSON.parse(stored) as Omit<PendingHold, 'seatingAt'> & { seatingAt: string }
  if (hold.restaurantId !== restaurantId || hold.expiresAt <= Date.now()) return null
  return { ...hold, seatingAt: new Date(hold.seatingAt) }
}

export const keepHold = (hold: PendingHold | null) => write(HOLD, hold && JSON.stringify(hold))

export const keptProof = (code: string) => read(PROOF + code)
export const keepProof = (code: string, contact: string) => write(PROOF + code, contact)
