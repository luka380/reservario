import { useState } from 'react'

const same = (a: unknown, b: unknown) => JSON.stringify(a) === JSON.stringify(b)

const isRecord = (value: unknown): value is Record<string, unknown> =>
  typeof value === 'object' && value !== null && !Array.isArray(value)

/**
 * What a form holds once [stored] is no longer what it was [begun] from: whatever has been typed
 * stays, and everything else follows. The fields of an object are looked at one by one.
 */
export function merged<T>(draft: T, begun: T, stored: T): T {
  if (same(draft, begun)) return stored
  if (!isRecord(draft) || !isRecord(begun) || !isRecord(stored)) return draft
  const fields = Object.keys(stored).map((name) => [name, same(draft[name], begun[name]) ? stored[name] : draft[name]])
  return Object.fromEntries(fields) as T
}

/**
 * The state of a form for something that is stored on the server and can change under it: by this
 * very form being saved, or by a colleague. Nothing that was typed is ever lost to that.
 */
export function useDraft<T>(stored: T): [T, (next: T) => void] {
  const [draft, setDraft] = useState(stored)
  const [begun, setBegun] = useState(stored)
  if (!same(stored, begun)) {
    setBegun(stored)
    setDraft(merged(draft, begun, stored))
  }
  return [draft, setDraft]
}
