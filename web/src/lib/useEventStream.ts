import { useEffect, useRef, useState } from 'react'
import { useQueryClient } from '@tanstack/react-query'
import { sessionSnapshot } from '@/auth/session'

export type StreamState = 'connecting' | 'live' | 'reconnecting'

export interface LiveEvent {
  eventId: string
  eventType: string
  restaurantId: string
  streamId: string
  occurredAt: string
  actor: string
}

/**
 * The live floor.
 *
 * Read with `fetch` rather than `EventSource`, because `EventSource` cannot send an
 * Authorization header — it can only carry cookies. The gateway authenticates from the
 * header, and the alternative, putting an access token in the query string, would write a
 * live credential into every proxy log and browser history between here and there.
 *
 * Each event invalidates the query keys it touches rather than patching cached objects by
 * hand. Patching means re-implementing, badly, rules the server already applies, and a
 * missed event leaves the screen quietly wrong. Invalidation costs a refetch, so a dropped
 * event costs a stale second and reconnection needs no replay logic at all.
 */
export function useEventStream(restaurantId: string | undefined, enabled = true): StreamState {
  const queryClient = useQueryClient()
  const [state, setState] = useState<StreamState>('connecting')
  const attempt = useRef(0)

  useEffect(() => {
    if (!restaurantId || !enabled) return

    const controller = new AbortController()
    let retryTimer: ReturnType<typeof setTimeout> | null = null
    let stopped = false

    const invalidate = (eventType: string) => {
      for (const key of KEYS_FOR[eventType] ?? ['floor']) {
        void queryClient.invalidateQueries({ queryKey: [key, restaurantId] })
      }
    }

    const connect = async () => {
      if (stopped) return
      try {
        const token = sessionSnapshot().accessToken
        const response = await fetch(`/api/restaurants/${restaurantId}/events`, {
          headers: {
            Accept: 'text/event-stream',
            ...(token ? { Authorization: `Bearer ${token}` } : {}),
          },
          signal: controller.signal,
          credentials: 'include',
        })
        if (!response.ok || !response.body) throw new Error(`stream refused: ${response.status}`)

        setState('live')
        attempt.current = 0
        await readFrames(response.body, (frame) => {
          // A comment frame carries no event; it is the gateway keeping the pipe visibly
          // open, which is exactly what tells us the connection is still good.
          setState('live')
          if (frame.event) invalidate(frame.event)
        })
        // The server closed the stream cleanly; treat it as a disconnect and come back.
        throw new Error('stream ended')
      } catch (failure) {
        if (stopped || controller.signal.aborted) return
        setState('reconnecting')
        // Backing off matters: a gateway restart otherwise draws a reconnect storm from
        // every screen in the building at the same instant.
        const delay = Math.min(1000 * 2 ** attempt.current++, 30_000)
        retryTimer = setTimeout(() => void connect(), delay)
        if (import.meta.env.DEV) console.debug('live stream retrying', failure)
      }
    }

    void connect()
    return () => {
      stopped = true
      if (retryTimer) clearTimeout(retryTimer)
      controller.abort()
    }
  }, [restaurantId, enabled, queryClient])

  return state
}

interface Frame {
  event: string | null
  data: string
}

/**
 * Turns the byte stream into SSE frames.
 *
 * Small enough to own outright, and owning it is what lets the request carry a header.
 * Frames are separated by a blank line; a line beginning with `:` is a comment and carries
 * only the fact that the connection is alive.
 */
export async function readFrames(
  body: ReadableStream<Uint8Array>,
  onFrame: (frame: Frame) => void,
): Promise<void> {
  const reader = body.getReader()
  const decoder = new TextDecoder()
  let buffer = ''

  for (;;) {
    const { done, value } = await reader.read()
    if (done) return
    buffer += decoder.decode(value, { stream: true })

    let split: number
    while ((split = buffer.indexOf('\n\n')) !== -1) {
      const block = buffer.slice(0, split)
      buffer = buffer.slice(split + 2)

      let event: string | null = null
      const data: string[] = []
      for (const line of block.split('\n')) {
        if (line.startsWith(':')) continue
        if (line.startsWith('event:')) event = line.slice(6).trim()
        else if (line.startsWith('data:')) data.push(line.slice(5).trim())
      }
      onFrame({ event, data: data.join('\n') })
    }
  }
}

/** Which cached questions a given event makes stale. */
const KEYS_FOR: Record<string, string[]> = {
  'reservation.confirmed': ['reservations', 'day-grid', 'floor'],
  'reservation.changed': ['reservations', 'day-grid', 'floor'],
  'reservation.cancelled': ['reservations', 'day-grid', 'floor'],
  'reservation.seated': ['reservations', 'day-grid', 'floor', 'sessions'],
  'reservation.completed': ['reservations', 'day-grid', 'floor', 'sessions'],
  'reservation.no_show': ['reservations', 'day-grid', 'floor'],
  'tables.reassigned': ['reservations', 'day-grid', 'floor'],
  'table.blocked': ['day-grid', 'floor'],
  'table.changed': ['floor-plan', 'floor'],
  'table.retired': ['floor-plan', 'floor'],
  'session.changed': ['sessions', 'session', 'floor'],
  'order.lines_added': ['session', 'bills'],
  'order.line_voided': ['session', 'bills'],
  'course.fired': ['session'],
  'payment.taken': ['bills', 'session'],
  'receipt.issued': ['bills', 'session', 'sessions', 'floor'],
  'businessday.materialized': ['days', 'day-grid'],
  'businessday.overridden': ['days', 'day-grid'],
}
