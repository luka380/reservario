import { describe, expect, it } from 'vitest'
import { freePlace, nextLabel, snapped } from '../floor/tableForm'

describe('drawing the floor', () => {
  it('puts a new table where there is none', () => {
    const first = freePlace([])
    const second = freePlace([first])

    expect(second.posX).toBeGreaterThanOrEqual(first.posX + first.width)
    const all = [first]
    for (let i = 0; i < 30; i++) all.push(freePlace(all))
    expect(new Set(all.map((box) => `${box.posX}/${box.posY}`)).size).toBe(all.length)
  })

  it('names it after the last one', () => {
    expect(nextLabel([])).toBe('S1')
    expect(nextLabel(['S1', 'S2'])).toBe('S3')
    expect(nextLabel(['B9', 'B10', 'B11', 'B2'].slice(0, 3))).toBe('B12')
    expect(nextLabel(['S3', 'S4', 'S2'])).toBe('S5')
    expect(nextLabel(['Separe'])).toBe('')
  })

  it('keeps a table on the grid, inside the room and big enough to press', () => {
    expect(snapped({ posX: 13, posY: -40, width: 7, height: 88 })).toEqual({ posX: 10, posY: 0, width: 40, height: 90 })
  })
})
