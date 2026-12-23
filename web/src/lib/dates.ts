import { formatInTimeZone, fromZonedTime } from 'date-fns-tz'
import type { Timestamp } from '@bufbuild/protobuf/wkt'
import type { BusinessDate } from '@/api/gen/reservario/common/v1/common_pb.js'

/** A calendar date as `yyyy-mm-dd`. It belongs to the restaurant and has no zone of its own. */
export type IsoDate = string

export function instantOf(timestamp: Timestamp | undefined): Date | undefined {
  if (!timestamp) return undefined
  return new Date(Number(timestamp.seconds) * 1000 + Math.floor(timestamp.nanos / 1e6))
}

export const msOf = (timestamp: Timestamp | undefined): number => instantOf(timestamp)?.getTime() ?? 0

export const todayIn = (timezone: string, now: number = Date.now()): IsoDate =>
  formatInTimeZone(now, timezone, 'yyyy-MM-dd')

export const clockIn = (instant: Date | number, timezone: string): string => formatInTimeZone(instant, timezone, 'HH:mm')

/** The moment a restaurant's clock shows [time] on [date]. */
export const instantAt = (date: IsoDate, time: string, timezone: string): Date =>
  fromZonedTime(`${date}T${time}:00`, timezone)

/** Reckoned at noon UTC, where no change of the clocks can turn one day into another. */
export function addDays(date: IsoDate, days: number): IsoDate {
  const noon = new Date(`${date}T12:00:00Z`)
  noon.setUTCDate(noon.getUTCDate() + days)
  return noon.toISOString().slice(0, 10)
}

/** 0 is Monday, as in a schedule rule's weekday mask. */
export const weekdayOf = (date: IsoDate): number => (new Date(`${date}T12:00:00Z`).getUTCDay() + 6) % 7

export function toBusinessDate(date: IsoDate): { year: number; month: number; day: number } {
  const [year = 0, month = 0, day = 0] = date.split('-').map(Number)
  return { year, month, day }
}

export function isoOf(date: BusinessDate | undefined): IsoDate {
  if (!date) return ''
  return `${date.year}-${String(date.month).padStart(2, '0')}-${String(date.day).padStart(2, '0')}`
}
