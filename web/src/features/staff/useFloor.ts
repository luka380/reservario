import { useMemo } from 'react'
import { useQuery } from '@tanstack/react-query'
import { booking } from '@/api/booking'
import { pos } from '@/api/pos'
import { floorPlans } from '@/api/restaurants'
import { useHere, useServiceDate } from '@/routes/here'
import { useNow } from '@/lib/useNow'
import type { IsoDate } from '@/lib/dates'
import { floorUnits } from './floorModel'

export const useFloorPlan = () => {
  const { id } = useHere()
  return useQuery({ queryKey: ['floor-plan', id], queryFn: () => floorPlans.get(id) })
}

export const useDayGrid = (date: IsoDate) => {
  const { id } = useHere()
  return useQuery({ queryKey: ['day-grid', id, date], queryFn: () => booking.dayGrid(id, date) })
}

export const useBookings = (date: IsoDate) => {
  const { id } = useHere()
  return useQuery({ queryKey: ['reservations', id, date], queryFn: () => booking.on(id, date) })
}

/** The bills that are open. Not everybody at the door may see them, and those get none. */
export const useOpenSessions = () => {
  const { id, can } = useHere()
  return useQuery({ queryKey: ['sessions', id], enabled: can('order:create'), queryFn: () => pos.openSessions(id) })
}

/** Everything the floor is drawn from, put together. */
export function useFloor() {
  const date = useServiceDate()
  const now = useNow()
  const plan = useFloorPlan()
  const grid = useDayGrid(date)
  const bookings = useBookings(date)
  const sessions = useOpenSessions()

  const units = useMemo(
    () =>
      plan.data && bookings.data && grid.data
        ? floorUnits(
            {
              plan: plan.data,
              grid: grid.data,
              reservations: bookings.data.reservations,
              sessions: sessions.data?.sessions ?? [],
            },
            now,
          )
        : undefined,
    [plan.data, grid.data, bookings.data, sessions.data, now],
  )
  const failed = [plan, grid, bookings, sessions].find((query) => query.error)

  return {
    date,
    now,
    units,
    plan: plan.data,
    reservations: bookings.data?.reservations ?? [],
    error: failed?.error,
    retry: () => void failed?.refetch(),
  }
}
