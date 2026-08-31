import { describe, expect, it } from 'vitest'
import { create } from '@bufbuild/protobuf'
import { MoneySchema, BusinessDateSchema } from '@/api/gen/reservario/common/v1/common_pb.js'
import { formatBusinessDate, formatMoney, formatQuantity, formatTime, people } from '../format'

describe('Serbian formatting', () => {
  it('writes money the way a Serbian receipt does', () => {
    const total = create(MoneySchema, { amountMinor: 486000n, currency: 'RSD' })

    // Serbian groups with a dot and decimalises with a comma — the opposite of English.
    expect(formatMoney(total).replace(/\u00A0/g, ' ')).toBe('4.860,00 RSD')
  })

  it('shows the restaurant’s hour, not the reader’s', () => {
    // 18:30 in Belgrade, written as the UTC instant that crosses the wire.
    const instant = '2026-09-12T16:30:00Z'

    expect(formatTime(instant, 'Europe/Belgrade')).toBe('18:30')
    expect(formatTime(instant, 'Europe/London')).toBe('17:30')
  })

  it('writes a business date the way it is spoken', () => {
    const date = create(BusinessDateSchema, { year: 2026, month: 9, day: 12 })

    expect(formatBusinessDate(date)).toBe('12.09.2026.')
  })

  it('prints a decimal quantity as a person would read it', () => {
    // The wire carries "1.000" because half a bottle is a real order and a float is not a
    // safe way to carry one. Printed raw on a till it reads as a thousand.
    expect(formatQuantity('1.000')).toBe('1')
    expect(formatQuantity('0.500')).toBe('0,5')
    expect(formatQuantity('2.000')).toBe('2')
  })

  it('makes the count agree with the noun', () => {
    expect(people(1)).toBe('1 osoba')
    expect(people(2)).toBe('2 osobe')
    expect(people(4)).toBe('4 osobe')
    expect(people(5)).toBe('5 osoba')
    // The trap: 11-14 take the many-form even though they end in 1-4.
    expect(people(11)).toBe('11 osoba')
    expect(people(12)).toBe('12 osoba')
    expect(people(21)).toBe('21 osoba')
    expect(people(22)).toBe('22 osobe')
  })
})
