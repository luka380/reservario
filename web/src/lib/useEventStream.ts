import { useEffect, useState } from 'react'
import { useQueryClient } from '@tanstack/react-query'
import { http, renewToken } from '@/api/client'
import { sessionSnapshot } from '@/auth/session'
import { language } from '@/i18n'

export type StreamState = 'connecting' | 'live' | 'reconnecting'

const LONGEST_WAIT = 30_000
/** A connection that ends sooner than this counts as one that failed. */
const BRIEF = 10_000

/**
 * Keeps a restaurant's screens up to date with what others do.
 *
 * An event marks the cached answers it touches as out of date and they are fetched again, so
 * the server's rules are not repeated here. After a gap everything is fetched again, because
 * nobody knows what was missed.
 *
 * Read with `fetch` because `EventSource` cannot send an Authorization header, and a token in
 * the address would end up in logs.
 */
export function useEventStream(restaurantId: string | undefined): StreamState {
  const queryClient = useQueryClient()
  const [state, setState] = useState<StreamState>('connecting')

  useEffect(() => {
    if (!restaurantId) return
    const controller = new AbortController()
    let timer: ReturnType<typeof setTimeout> | undefined
    let failures = 0
    let missed = false

    const forget = (keys: string[]) => {
      for (const key of keys) void queryClient.invalidateQueries({ queryKey: [key, restaurantId] })
      // Restaurants are cached by their address, which an event does not carry.
      if (keys.includes('restaurant')) void queryClient.invalidateQueries({ queryKey: ['restaurant'] })
    }

    const connect = async () => {
      try {
        const body = await open(restaurantId, controller.signal)
        if (missed) forget(ALL_KEYS)
        missed = true
        const since = Date.now()
        setState('live')
        await readFrames(body, (event) => {
          if (event) forget(staleAfter(event))
        })
        failures = Date.now() - since < BRIEF ? failures + 1 : 0
      } catch {
        failures += 1
      }
      if (controller.signal.aborted) return
      setState('reconnecting')
      timer = setTimeout(() => void connect(), Math.min(1000 * 2 ** failures, LONGEST_WAIT))
    }

    void connect()
    return () => {
      controller.abort()
      clearTimeout(timer)
    }
  }, [restaurantId, queryClient])

  return state
}

/** The server ends a stream when the token it was opened with runs out, so a 401 is routine. */
async function open(restaurantId: string, signal: AbortSignal): Promise<ReadableStream<Uint8Array>> {
  const request = (token: string | null) =>
    fetch(`${http.defaults.baseURL}/restaurants/${restaurantId}/events`, {
      headers: { Accept: 'text/event-stream', 'Accept-Language': language(), Authorization: `Bearer ${token ?? ''}` },
      signal,
    })
  let response = await request(sessionSnapshot().accessToken)
  if (response.status === 401) response = await request(await renewToken())
  if (!response.ok || !response.body) throw new Error(`stream refused: ${response.status}`)
  return response.body
}

/** Splits server-sent events out of the bytes, passing on each one's name. */
export async function readFrames(body: ReadableStream<Uint8Array>, onEvent: (event: string | null) => void): Promise<void> {
  const reader = body.getReader()
  const decoder = new TextDecoder()
  let buffer = ''
  for (;;) {
    const { done, value } = await reader.read()
    if (done) return
    buffer += decoder.decode(value, { stream: true })
    const blocks = buffer.split('\n\n')
    buffer = blocks.pop() ?? ''
    for (const block of blocks) {
      const name = block.split('\n').find((line) => line.startsWith('event:'))
      onEvent(name ? name.slice('event:'.length).trim() : null)
    }
  }
}

const SEATING = ['reservations', 'day-grid', 'sessions', 'guests']
const TILL = ['sessions', 'session', 'bills', 'receipts', 'takings']
const DAY = ['days', 'day-grid', 'schedule-preview']
const FLOOR = ['floor-plan', 'day-grid']
const TEAM = ['staff', 'roster', 'users']

/** What each kind of event makes out of date, by the first word of its name. */
const STALE: Record<string, string[]> = {
  reservation: SEATING,
  tables: [...SEATING, 'floor-plan'],
  guest: ['guests', 'reservations'],
  session: [...TILL, ...SEATING],
  order: TILL,
  bill: TILL,
  discount: TILL,
  payment: TILL,
  receipt: TILL,
  table: FLOOR,
  area: FLOOR,
  combination: FLOOR,
  businessday: DAY,
  turntimes: ['turn-times', 'day-grid'],
  staff: TEAM,
  shift: TEAM,
  assignment: TEAM,
  restaurant: ['restaurant'],
}

const ALL_KEYS = [...new Set(Object.values(STALE).flat())]

export const staleAfter = (eventType: string): string[] => [...(STALE[eventType.split('.')[0]!] ?? ALL_KEYS), 'timeline']
