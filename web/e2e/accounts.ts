import { randomUUID } from 'node:crypto'
import { PEOPLE } from '../../deploy/seed/lib.mjs'

/** The people the seed creates. */
export const ACCOUNTS = PEOPLE

export type Role = keyof typeof ACCOUNTS

export const SLUG = 'tri-sesira'

/** Somebody nobody has seen before, so that a test can run any number of times. */
export function stranger(name: string) {
  const unique = randomUUID().slice(0, 8)
  return { displayName: name, email: `${unique}@example.com`, password: `Lozinka-${unique}-1`, unique }
}
