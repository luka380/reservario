import { describe, expect, it } from 'vitest'
import { roundSums } from '../billMath'

describe('the cash people hand over', () => {
  it.each([
    ['RSD', 138_400, [140_000, 150_000, 200_000]],
    ['USD', 1384, [1500, 2000, 5000]],
    ['EUR', 1000, [2000, 5000, 10_000]],
    ['HUF', 1_250_000, [1_300_000, 1_400_000, 1_500_000]],
  ])('comes in the notes of %s', (currency, amount, sums) => {
    expect(roundSums(amount, currency)).toEqual(sums)
  })
})
