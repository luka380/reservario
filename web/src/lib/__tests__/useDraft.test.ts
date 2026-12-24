import { act, renderHook } from '@testing-library/react'
import { describe, expect, it } from 'vitest'
import { useDraft } from '../useDraft'

describe('a form for something stored on the server', () => {
  const form = (stored: { name: string; seats: number }) =>
    renderHook(({ stored }) => useDraft(stored), { initialProps: { stored } })

  it('keeps what was typed while the last change was being saved', () => {
    const { result, rerender } = form({ name: 'Kafana', seats: 4 })
    act(() => result.current[1]({ name: 'Bistro', seats: 4 }))
    act(() => result.current[1]({ name: 'Bistro kod mosta', seats: 4 }))

    rerender({ stored: { name: 'Bistro', seats: 4 } })

    expect(result.current[0]).toEqual({ name: 'Bistro kod mosta', seats: 4 })
  })

  it('follows a colleague in the fields nobody here has touched', () => {
    const { result, rerender } = form({ name: 'Kafana', seats: 4 })
    act(() => result.current[1]({ name: 'Bistro', seats: 4 }))

    rerender({ stored: { name: 'Kafana', seats: 6 } })

    expect(result.current[0]).toEqual({ name: 'Bistro', seats: 6 })
  })

  it('takes a list as one thing', () => {
    const { result, rerender } = renderHook(({ stored }) => useDraft(stored), { initialProps: { stored: [1, 2] } })
    act(() => result.current[1]([1, 2, 3]))

    rerender({ stored: [1] })

    expect(result.current[0]).toEqual([1, 2, 3])
  })
})
