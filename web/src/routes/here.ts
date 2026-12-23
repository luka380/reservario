import { createContext, useContext } from 'react'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import type { Restaurant } from '@/api/gen/reservario/restaurant/v1/restaurant_service_pb.js'
import { schedules } from '@/api/schedules'
import { addDays, isoOf, msOf, todayIn, type IsoDate } from '@/lib/dates'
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

/**
 * Something a button does here. When it is done, the answers it makes out of date are fetched
 * again without waiting for the live feed to say so.
 */
export function useAction<Input = void, Output = unknown>(
  run: (input: Input) => Promise<Output>,
  { stale, onDone }: { stale: string[]; onDone?: (output: Output, input: Input) => void },
) {
  const { id } = useHere()
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: run,
    onSuccess: (output, input) => {
      onDone?.(output, input)
      for (const key of stale) void queryClient.invalidateQueries({ queryKey: [key, id] })
    },
  })
}

/**
 * The date the restaurant is working on. After midnight that is still yesterday, for as long
 * as last night's service goes on.
 */
export function useServiceDate(): IsoDate {
  const { id, timezone } = useHere()
  const now = useNow()
  const today = todayIn(timezone, now)
  const yesterday = addDays(today, -1)
  const { data } = useQuery({
    queryKey: ['days', id, yesterday, today],
    queryFn: () => schedules.days(id, yesterday, today),
  })
  const lastNight = data?.days.find((day) => isoOf(day.date) === yesterday && day.status === 'OPEN')
  return lastNight?.windows.some((window) => msOf(window.closesAt) > now) ? yesterday : today
}
