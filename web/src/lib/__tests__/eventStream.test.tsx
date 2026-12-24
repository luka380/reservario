import { QueryClient, QueryClientProvider, useQuery } from '@tanstack/react-query'
import { renderHook, waitFor } from '@testing-library/react'
import type { ReactNode } from 'react'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { readFrames, staleAfter, useEventStream } from '../useEventStream'

function streamOf(...chunks: string[]): ReadableStream<Uint8Array> {
  const encoder = new TextEncoder()
  return new ReadableStream({
    start(controller) {
      for (const chunk of chunks) controller.enqueue(encoder.encode(chunk))
      controller.close()
    },
  })
}

describe('reading the live stream', () => {
  it('reads the name of an event', async () => {
    const frames: unknown[] = []
    await readFrames(
      streamOf('event:reservation.seated\ndata:{"eventType":"reservation.seated"}\n\n'),
      (f) => frames.push(f),
    )

    expect(frames).toEqual(['reservation.seated'])
  })

  it('reads what came with an event', async () => {
    const frames: unknown[] = []
    await readFrames(streamOf('event:feed\ndata:{"live":false}\n\n'), (event, data) => frames.push([event, data]))

    expect(frames).toEqual([['feed', '{"live":false}']])
  })

  it('survives a frame arriving in pieces', async () => {
    // A network split mid-frame is ordinary; a parser that assumes whole frames per chunk
    // drops the event and the floor silently stops updating.
    const frames: unknown[] = []
    await readFrames(streamOf('event:table.bl', 'ocked\ndata:{"a"', ':1}\n\n'), (f) => frames.push(f))

    expect(frames).toEqual(['table.blocked'])
  })

  it('reads several frames from one chunk', async () => {
    const frames: unknown[] = []
    await readFrames(streamOf('event:a\ndata:1\n\nevent:b\ndata:2\n\n'), (f) => frames.push(f))

    expect(frames).toHaveLength(2)
  })

  it('treats a comment as a heartbeat carrying no event', async () => {
    const frames: (string | null)[] = []
    await readFrames(streamOf(':connected\n\n:ping\n\n'), (f) => frames.push(f))

    expect(frames).toEqual([null, null])
  })
})

describe('what an event makes out of date', () => {
  // The names are the ones the services publish, not ones that sound right.
  it.each([
    ['session.opened', 'sessions'],
    ['order.lines.added', 'session'],
    ['order.line.voided', 'bills'],
    ['payment.taken', 'bills'],
    ['bill.settled', 'takings'],
    ['reservation.confirmed', 'reservations'],
    ['reservation.seated', 'day-grid'],
    ['reservation.tables.assigned', 'reservations'],
    ['table.divided', 'floor-plan'],
    ['table.blocked', 'day-grid'],
    ['businessday.overridden', 'days'],
    ['businessday.today.edited', 'day-grid'],
    ['turntimes.changed', 'turn-times'],
    ['shift.published', 'roster'],
    ['staff.deactivated', 'staff'],
    ['restaurant.changed', 'restaurant'],
  ])('%s refreshes %s', (event, key) => {
    expect(staleAfter(event)).toContain(key)
  })

  it('does not ask for the whole restaurant again because of one order', () => {
    expect(staleAfter('order.lines.added')).not.toContain('floor-plan')
  })

  it('refreshes everything for a name it does not know', () => {
    expect(staleAfter('something.new')).toEqual(expect.arrayContaining(['reservations', 'sessions', 'floor-plan', 'timeline']))
  })
})

describe('a page that listens', () => {
  afterEach(() => vi.unstubAllGlobals())

  it('asks once for what sixty events at once have changed', async () => {
    // Publishing the hours says so for every day, and three hundred questions a minute is the limit.
    const day = 'event:businessday.materialized\ndata:{}\n\n'
    let answer!: (response: Response) => void
    vi.stubGlobal('fetch', () => new Promise<Response>((resolve) => (answer = resolve)))
    const days = vi.fn(() => Promise.resolve('days'))
    const client = new QueryClient()
    const wrapper = ({ children }: { children: ReactNode }) => <QueryClientProvider client={client}>{children}</QueryClientProvider>
    const page = renderHook(
      () => {
        useQuery({ queryKey: ['days', 'r1'], queryFn: days })
        return useEventStream('r1')
      },
      { wrapper },
    )
    await waitFor(() => expect(days).toHaveBeenCalledTimes(1))

    const open = new ReadableStream<Uint8Array>({
      async start(controller) {
        for (let n = 0; n < 60; n++) {
          controller.enqueue(new TextEncoder().encode(day))
          await new Promise((resolve) => setTimeout(resolve, 1))
        }
      },
    })
    answer(new Response(open))

    await waitFor(() => expect(page.result.current).toBe('live'))
    await new Promise((resolve) => setTimeout(resolve, 900))
    expect(days.mock.calls.length).toBeGreaterThan(1)
    expect(days.mock.calls.length).toBeLessThanOrEqual(3)
    page.unmount()
  })
})
