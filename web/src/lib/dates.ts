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

/** When the first service of a day opens and the last one closes, in milliseconds. Neither, on a day that is closed. */
export interface DayHours {
  opensAt?: number
  closesAt?: number
}

/** The hours of the days a restaurant has published, by date. */
export type HoursByDate = Map<IsoDate, DayHours>

const TURN_OF_THE_DAY = '05:00'

/**
 * When business day [date] begins, and the one before it ends: at five in the morning, later when
 * last night is still going on, earlier when the new day has already opened. Before the first day
 * that was published there was no last night. The services go by the same rule, in `RestaurantClock`.
 */
export function startOfBusiness(date: IsoDate, hours: HoursByDate, timezone: string): number {
  const lastNight = hours.get(addDays(date, -1))
  if (!lastNight) return instantAt(date, '00:00', timezone).getTime()
  const turn = instantAt(date, TURN_OF_THE_DAY, timezone).getTime()
  const opened = Math.min(turn, hours.get(date)?.opensAt ?? turn)
  return Math.max(opened, lastNight.closesAt ?? opened)
}

/** The evening a moment belongs to. After midnight that is not the date on the calendar. */
export function businessDateAt(moment: number, hours: HoursByDate, timezone: string): IsoDate {
  const date = todayIn(timezone, moment)
  return moment < startOfBusiness(date, hours, timezone) ? addDays(date, -1) : date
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
