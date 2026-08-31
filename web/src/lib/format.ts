import { formatInTimeZone } from 'date-fns-tz'
import type { Money } from '@/api/gen/reservario/common/v1/common_pb.js'
import type { BusinessDate } from '@/api/gen/reservario/common/v1/common_pb.js'
import type { Timestamp } from '@bufbuild/protobuf/wkt'

const LOCALE = 'sr-RS'

/**
 * A protobuf Timestamp as a Date.
 *
 * Seconds arrive as a bigint because an int64 does not fit a JS number safely. Instants in
 * this system are all within a few decades of now, so the conversion is exact — but the
 * conversion has to be written down once rather than guessed at each call site.
 */
export function instantOf(timestamp: Timestamp | undefined): Date | undefined {
  if (!timestamp) return undefined
  return new Date(Number(timestamp.seconds) * 1000 + Math.floor(timestamp.nanos / 1e6))
}

/**
 * Money, in the currency it was priced in.
 *
 * The amount is minor units in an int64 — 486000 is 4.860,00 RSD — because a price that
 * has been through a floating point number is a price nobody can reconcile. `Intl` gets
 * the Serbian grouping and decimal separators right, which are the opposite of English.
 */
export function formatMoney(money: Money | undefined): string {
  if (!money) return ''
  const amount = Number(money.amountMinor) / 100
  return new Intl.NumberFormat(LOCALE, {
    style: 'currency',
    currency: money.currency || 'RSD',
    minimumFractionDigits: 2,
  }).format(amount)
}

/** The same, without the currency — for a column where the unit is in the header. */
export function formatAmount(money: Money | undefined): string {
  if (!money) return ''
  return new Intl.NumberFormat(LOCALE, { minimumFractionDigits: 2 }).format(
    Number(money.amountMinor) / 100,
  )
}

/**
 * A time in the *restaurant's* zone, not the browser's.
 *
 * A guest booking a Belgrade table from a laptop still set to London must see the hour
 * they will actually arrive. Everything crossing the wire is an instant; the zone is a
 * property of the restaurant and is applied only for display.
 */
export function formatTime(instant: Date | string | undefined, timeZone: string): string {
  if (!instant) return ''
  return formatInTimeZone(new Date(instant), timeZone, 'HH:mm')
}

export function formatDateTime(instant: Date | string | undefined, timeZone: string): string {
  if (!instant) return ''
  return formatInTimeZone(new Date(instant), timeZone, 'dd.MM.yyyy. HH:mm')
}

export function formatDate(instant: Date | string | undefined, timeZone: string): string {
  if (!instant) return ''
  return formatInTimeZone(new Date(instant), timeZone, 'dd.MM.yyyy.')
}

/** True when the reader's clock disagrees with the restaurant's, so the UI can say so. */
export function zoneDiffers(timeZone: string): boolean {
  return Intl.DateTimeFormat().resolvedOptions().timeZone !== timeZone
}

/** A business date is a calendar date the restaurant owns; it has no zone of its own. */
export function businessDateToIso(date: BusinessDate | undefined): string {
  if (!date) return ''
  return `${date.year}-${String(date.month).padStart(2, '0')}-${String(date.day).padStart(2, '0')}`
}

export function formatBusinessDate(date: BusinessDate | undefined): string {
  if (!date) return ''
  return `${String(date.day).padStart(2, '0')}.${String(date.month).padStart(2, '0')}.${date.year}.`
}

export function isoToday(): string {
  const now = new Date()
  return `${now.getFullYear()}-${String(now.getMonth() + 1).padStart(2, '0')}-${String(now.getDate()).padStart(2, '0')}`
}

/**
 * Serbian counts agree with their noun.
 *
 * 1 osoba, 2–4 osobe, 5+ osoba — and 11–14 take the last form despite ending in 1–4,
 * which is the rule an English-shaped pluralisation always gets wrong.
 */
export function people(count: number): string {
  const lastTwo = count % 100
  const last = count % 10
  if (lastTwo >= 11 && lastTwo <= 14) return `${count} osoba`
  if (last === 1) return `${count} osoba`
  if (last >= 2 && last <= 4) return `${count} osobe`
  return `${count} osoba`
}

/**
 * A quantity, the way a till should print it.
 *
 * Quantities cross the wire as decimal text — "1.000", "0.500" — because a half bottle is a
 * real thing and a float is not a safe way to carry one. Printed raw it reads as "1.000×",
 * which looks like a thousand.
 */
export function formatQuantity(quantity: string): string {
  const value = Number(quantity)
  if (!Number.isFinite(value)) return quantity
  return new Intl.NumberFormat(LOCALE, { maximumFractionDigits: 3 }).format(value)
}
