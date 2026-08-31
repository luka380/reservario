import { describe, expect, it } from 'vitest'
import { readFrames } from '../useEventStream'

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
  it('reads a named event with its payload', async () => {
    const frames: unknown[] = []
    await readFrames(
      streamOf('event:reservation.seated\ndata:{"eventType":"reservation.seated"}\n\n'),
      (f) => frames.push(f),
    )

    expect(frames).toEqual([
      { event: 'reservation.seated', data: '{"eventType":"reservation.seated"}' },
    ])
  })

  it('survives a frame arriving in pieces', async () => {
    // A network split mid-frame is ordinary; a parser that assumes whole frames per chunk
    // drops the event and the floor silently stops updating.
    const frames: unknown[] = []
    await readFrames(streamOf('event:table.bl', 'ocked\ndata:{"a"', ':1}\n\n'), (f) => frames.push(f))

    expect(frames).toEqual([{ event: 'table.blocked', data: '{"a":1}' }])
  })

  it('reads several frames from one chunk', async () => {
    const frames: unknown[] = []
    await readFrames(streamOf('event:a\ndata:1\n\nevent:b\ndata:2\n\n'), (f) => frames.push(f))

    expect(frames).toHaveLength(2)
  })

  it('treats a comment as a heartbeat carrying no event', async () => {
    const frames: { event: string | null }[] = []
    await readFrames(streamOf(':connected\n\n:ping\n\n'), (f) => frames.push(f))

    expect(frames.map((f) => f.event)).toEqual([null, null])
  })
})
