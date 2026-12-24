import { afterEach, describe, expect, it } from 'vitest'
import { create } from '@bufbuild/protobuf'
import { MoneySchema } from '@/api/gen/reservario/common/v1/common_pb.js'
import { chooseLanguage } from '@/i18n'
import { amountText, formatDay, formatMoney, formatQuantity, formatTime, numberText, parseAmount, parseDecimal, people } from '../format'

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
    expect(formatDay('2026-09-12')).toBe('subota, 12. septembar 2026.')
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

describe('reading what somebody typed', () => {
  it.each([
    ['100', 10000],
    ['1.200,50', 120050],
    ['1,200.50', 120050],
    ['1200,5', 120050],
    ['1.200', 120000],
    [' 1 200 ', 120000],
    ['0', 0],
  ])('%s is an amount', (text, minor) => {
    expect(parseAmount(text)).toBe(minor)
  })

  it.each(['', 'sto', '-5', '1,2,3', '12,345,6', '1e5'])('%s is not', (text) => {
    expect(parseAmount(text)).toBeNull()
  })

  it('takes a comma in a quantity', () => {
    expect(parseDecimal('0,5')).toBe('0.5')
    expect(parseDecimal('dva')).toBeNull()
  })
})

describe('an amount in a field', () => {
  const amount = create(MoneySchema, { amountMinor: 1384n, currency: 'USD' })
  afterEach(() => chooseLanguage('sr'))

  it.each([
    ['sr', '13,84', '2,5'],
    ['en', '13.84', '2.5'],
  ] as const)('has the decimal sign of the language (%s) and is read back the same', (language, text, number) => {
    chooseLanguage(language)

    expect(amountText(amount)).toBe(text)
    expect(numberText('2.500')).toBe(number)
    expect(parseAmount(amountText(amount))).toBe(1384)
  })
})
