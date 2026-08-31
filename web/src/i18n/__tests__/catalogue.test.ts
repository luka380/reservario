import { describe, expect, it } from 'vitest'
import sr from '../sr.json'
import en from '../en.json'

type Tree = { [key: string]: string | Tree }

function keysOf(tree: Tree, prefix = ''): string[] {
  return Object.entries(tree).flatMap(([key, value]) => {
    const path = prefix ? `${prefix}.${key}` : key
    return typeof value === 'string' ? [path] : keysOf(value, path)
  })
}

function placeholdersOf(tree: Tree, prefix = ''): Record<string, string[]> {
  return Object.entries(tree).reduce<Record<string, string[]>>((acc, [key, value]) => {
    const path = prefix ? `${prefix}.${key}` : key
    if (typeof value === 'string') {
      acc[path] = [...value.matchAll(/\{\{(\w+)\}\}/g)].map((m) => m[1]!).sort()
    } else {
      Object.assign(acc, placeholdersOf(value, path))
    }
    return acc
  }, {})
}

describe('the string catalogue', () => {
  it('has the same keys in both languages', () => {
    const serbian = keysOf(sr as Tree).sort()
    const english = keysOf(en as Tree).sort()

    expect(serbian.filter((k) => !english.includes(k))).toEqual([])
    expect(english.filter((k) => !serbian.includes(k))).toEqual([])
  })

  it('has no empty strings, which render as a blank label', () => {
    const blanks = Object.entries(placeholdersOf(sr as Tree))
      .map(([key]) => key)
      .filter((key) => {
        const value = key.split('.').reduce<unknown>((node, part) => (node as Tree)[part], sr)
        return typeof value === 'string' && value.trim() === ''
      })

    expect(blanks).toEqual([])
  })

  it('uses the same placeholders in both languages', () => {
    // A translation that drops {{max}} silently loses the number the sentence is about.
    const serbian = placeholdersOf(sr as Tree)
    const english = placeholdersOf(en as Tree)

    const mismatched = Object.keys(serbian).filter(
      (key) => JSON.stringify(serbian[key]) !== JSON.stringify(english[key]),
    )

    expect(mismatched).toEqual([])
  })
})
