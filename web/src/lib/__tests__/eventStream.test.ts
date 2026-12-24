import { describe, expect, it } from 'vitest'
import { readFrames, staleAfter } from '../useEventStream'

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
