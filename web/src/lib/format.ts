import { formatInTimeZone } from 'date-fns-tz'
import { create } from '@bufbuild/protobuf'
import i18n, { language } from '@/i18n'
import { MoneySchema, type Money } from '@/api/gen/reservario/common/v1/common_pb.js'
import type { IsoDate } from './dates'

/** Latin script asked for by name: plain `sr-RS` gives Cyrillic month names. */
const locale = () => (language() === 'en' ? 'en-GB' : 'sr-Latn-RS')

export function money(amountMinor: bigint | number, currency: string): Money {
  return create(MoneySchema, { amountMinor: BigInt(amountMinor), currency })
}

export const minorOf = (amount: Money | undefined): number => Number(amount?.amountMinor ?? 0n)

export function formatMoney(amount: Money | undefined): string {
  if (!amount) return ''
  return formatDecimal(minorOf(amount) / 100, amount.currency)
}

export function formatDecimal(amount: number, currency: string): string {
  return new Intl.NumberFormat(locale(), {
    style: 'currency',
    currency: currency || 'RSD',
    currencyDisplay: 'code',
    minimumFractionDigits: 2,
  })
    .format(amount)
    .replaceAll('\u00a0', ' ')
}

/** A plain number as a field shows it, with the decimal sign of the language. */
export const numberText = (value: number | string): string => String(Number(value)).replace('.', language() === 'en' ? '.' : ',')

/** Money as a field shows it, to be read back by [parseAmount]. */
export function amountText(amount: Money | undefined): string {
  if (!amount) return ''
  const minor = minorOf(amount)
  if (minor % 100 === 0) return String(minor / 100)
  return (minor / 100).toFixed(2).replace('.', language() === 'en' ? '.' : ',')
}

/**
 * What somebody typed as an amount of money, in minor units, or null when it is not one.
 *
 * Both `1.200,50` and `1,200.50` are understood: the last separator is the decimal one unless
 * exactly three digits follow it, which no amount of money has.
 */
export function parseAmount(text: string): number | null {
  const compact = text.replace(/\s/g, '')
  const parts = /^(\d+(?:[.,]\d{3})*)(?:([.,])(\d{1,2}))?$/.exec(compact)
  // The same sign cannot both group the thousands and start the decimals.
  if (!parts || (parts[2] && parts[1]!.includes(parts[2]))) return null
  const whole = parts[1]!.replace(/[.,]/g, '')
  const minor = Number(whole) * 100 + Number((parts[3] ?? '').padEnd(2, '0'))
  return Number.isSafeInteger(minor) ? minor : null
}

/** A quantity or a percentage crosses the wire as decimal text, `1.000`. */
export function formatQuantity(quantity: string): string {
  const value = Number(quantity)
  if (!Number.isFinite(value)) return quantity
  return new Intl.NumberFormat(locale(), { maximumFractionDigits: 3 }).format(value)
}

/** What somebody typed as a quantity or percentage, as the decimal text the server reads. */
export function parseDecimal(text: string): string | null {
  const plain = text.trim().replace(',', '.')
  return /^\d+(\.\d{1,3})?$/.test(plain) ? plain : null
}

export function formatTime(instant: Date | string | number | undefined, timezone: string): string {
  if (instant === undefined || instant === '') return ''
  return formatInTimeZone(new Date(instant), timezone, 'HH:mm')
}

/** Every time on screen is the restaurant's, wherever the reader is. */
export function formatDateTime(instant: Date | string | undefined, timezone: string): string {
  if (!instant) return ''
  return new Intl.DateTimeFormat(locale(), {
    timeZone: timezone,
    weekday: 'short',
    day: 'numeric',
    month: 'short',
    year: 'numeric',
    hour: '2-digit',
    minute: '2-digit',
    hour12: false,
  }).format(new Date(instant))
}

export function formatDay(date: IsoDate, style: 'short' | 'long' = 'long'): string {
  if (!date) return ''
  return new Intl.DateTimeFormat(locale(), {
    timeZone: 'UTC',
    weekday: style,
    day: 'numeric',
    month: style,
    ...(style === 'long' ? { year: 'numeric' as const } : {}),
  }).format(new Date(`${date}T12:00:00Z`))
}

/** Monday first. */
export function weekdayName(index: number, style: 'short' | 'long' = 'short'): string {
  return new Intl.DateTimeFormat(locale(), { timeZone: 'UTC', weekday: style }).format(new Date(Date.UTC(2024, 0, 1 + index)))
}

/** True when the reader's clock disagrees with the restaurant's right now. */
export function zoneDiffers(timezone: string): boolean {
  const now = new Date()
  const mine = Intl.DateTimeFormat().resolvedOptions().timeZone
  return formatInTimeZone(now, timezone, 'xxx') !== formatInTimeZone(now, mine, 'xxx')
}

/** `1 osoba`, `2 osobe`, `5 osoba`. The forms are in the catalogue. */
export const people = (count: number): string => i18n.t('app.people', { count })
