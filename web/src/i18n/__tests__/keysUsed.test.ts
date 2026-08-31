import { readFileSync, readdirSync, statSync } from 'node:fs'
import { join } from 'node:path'
import { describe, expect, it } from 'vitest'
import sr from '../sr.json'

type Tree = { [key: string]: string | Tree }

function sourceFiles(dir: string): string[] {
  return readdirSync(dir).flatMap((entry) => {
    const path = join(dir, entry)
    if (statSync(path).isDirectory()) return entry === 'gen' ? [] : sourceFiles(path)
    return /\.tsx?$/.test(entry) && !entry.includes('.test.') ? [path] : []
  })
}

/** Every literal key passed to t(), with the file it came from. */
function keysUsed(): { key: string; file: string }[] {
  return sourceFiles('src').flatMap((file) => {
    const source = readFileSync(file, 'utf8')
    return [...source.matchAll(/\bt\(\s*'([a-zA-Z][\w.]*)'/g)].map((match) => ({
      key: match[1]!,
      file,
    }))
  })
}

function lookup(key: string): string | Tree | undefined {
  return key.split('.').reduce<string | Tree | undefined>((node, part) => {
    if (node === undefined || typeof node === 'string') return undefined
    return node[part]
  }, sr as Tree)
}

/**
 * A key that resolves to a group, not a string, renders as a raw error in the interface.
 *
 * `t('pos.method')` shipped as the label of a payment dropdown and printed
 * "key 'pos.method (sr)' returned an object instead of string" onto the till, because
 * `pos.method` is the group holding CASH, CARD and VOUCHER. Reusing a nearby key as a label
 * is easy to do and invisible until someone opens that screen.
 */
describe('the keys the code actually uses', () => {
  it('all exist in the catalogue', () => {
    const missing = keysUsed().filter(({ key }) => lookup(key) === undefined)

    expect(missing.map((m) => `${m.key} (${m.file})`)).toEqual([])
  })

  it('none of them resolve to a group instead of a string', () => {
    const groups = keysUsed().filter(({ key }) => typeof lookup(key) === 'object')

    expect(groups.map((m) => `${m.key} (${m.file})`)).toEqual([])
  })
})
