import { createContext, useContext, useEffect, useRef, type RefObject } from 'react'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import type { Restaurant } from '@/api/gen/reservario/restaurant/v1/restaurant_service_pb.js'
import type { BusinessDay } from '@/api/gen/reservario/restaurant/v1/schedule_service_pb.js'
import { schedules } from '@/api/schedules'
import { addDays, businessDateAt, isoOf, msOf, todayIn, type HoursByDate, type IsoDate } from '@/lib/dates'
import type { StreamState } from '@/lib/useEventStream'
import { useNow } from '@/lib/useNow'

/** The restaurant a staff or management page is about, and what the person looking may do there. */
export interface Here {
  restaurant: Restaurant
  id: string
  slug: string
  timezone: string
  currency: string
  can: (permission: string) => boolean
  live: StreamState
}

export const HereContext = createContext<Here | null>(null)

export function useHere(): Here {
  const here = useContext(HereContext)
  if (!here) throw new Error('useHere is for pages under /sala/:slug and /uprava/:slug')
  return here
}

/** What takes back each refusal now on screen. */
const refusals = new Set<RefObject<() => void>>()

/**
 * Something a button does here. When it is done, the answers it makes out of date are fetched
 * again without waiting for the live feed to say so, and what another button was refused before
 * is no longer shown beside the new state of things.
 */
export function useAction<Input = void, Output = unknown>(
  run: (input: Input) => Promise<Output>,
  { stale, onDone }: { stale: string[]; onDone?: (output: Output, input: Input) => void },
) {
  const { id } = useHere()
  const queryClient = useQueryClient()
  const takeBack = useRef(() => {})
  const action = useMutation({
    mutationFn: run,
    onError: () => refusals.add(takeBack),
    onSuccess: (output, input) => {
      // Not its own: that would take the answer away as well.
      refusals.delete(takeBack)
      refusals.forEach((refusal) => refusal.current())
      refusals.clear()
      onDone?.(output, input)
      for (const key of stale) void queryClient.invalidateQueries({ queryKey: [key, id] })
    },
  })
  useEffect(() => {
    takeBack.current = action.reset
    return () => void refusals.delete(takeBack)
  }, [action.reset])
  return action
}

export const hoursOf = (days: BusinessDay[]): HoursByDate =>
  new Map(
    days.map((day) => {
      const windows = day.status === 'OPEN' ? day.windows : []
      if (windows.length === 0) return [isoOf(day.date), {}]
      const opensAt = Math.min(...windows.map((window) => msOf(window.opensAt)))
      return [isoOf(day.date), { opensAt, closesAt: Math.max(...windows.map((window) => msOf(window.closesAt))) }]
    }),
  )

/** The date the restaurant is working on. After midnight that is still yesterday, until its day turns. */
export function useServiceDate(): IsoDate {
  const { id, timezone } = useHere()
  const now = useNow()
  const today = todayIn(timezone, now)
  const yesterday = addDays(today, -1)
  const { data } = useQuery({
    queryKey: ['days', id, yesterday, today],
    queryFn: () => schedules.days(id, yesterday, today),
  })
  return businessDateAt(now, hoursOf(data?.days ?? []), timezone)
}
