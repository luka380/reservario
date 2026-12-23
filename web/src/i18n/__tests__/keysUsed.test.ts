import { readFileSync, readdirSync, statSync } from 'node:fs'
import { join } from 'node:path'
import { describe, expect, it } from 'vitest'
import sr from '../sr.json'

type Tree = { [key: string]: string | Tree }

function sourceFiles(dir: string): string[] {
  return readdirSync(dir).flatMap((entry) => {
    const path = join(dir, entry)
    if (statSync(path).isDirectory()) return ['gen', '__tests__'].includes(entry) ? [] : sourceFiles(path)
    return /\.tsx?$/.test(entry) ? [path] : []
  })
}

const keysOf = (tree: Tree, prefix = ''): string[] =>
  Object.entries(tree).flatMap(([key, value]) => (typeof value === 'string' ? [prefix + key] : keysOf(value, `${prefix}${key}.`)))

/** A sentence with a number in it has a form for each kind of number, and is asked for without it. */
const catalogue = new Set(keysOf(sr).map((key) => key.replace(/_(one|few|other)$/, '')))

const sources = sourceFiles('src').map((file) => ({ file, text: readFileSync(file, 'utf8') }))

/** Every quoted text that starts like a key, because a call may choose between two. */
const used = sources.flatMap(({ file, text }) =>
  [...text.matchAll(/'([a-zA-Z]+(?:\.\w+)+)'/g)]
    .map((match) => ({ key: match[1]!, file }))
    .filter(({ key }) => key.split('.')[0]! in sr),
)

/** Keys put together from a value, like `floor.state.${state}`. */
const patterns = sources.flatMap(({ text }) =>
  [...text.matchAll(/t\(\s*\[?`([^`]+)`/g)].map((match) => new RegExp(`^${match[1]!.replace(/\$\{[^}]+\}/g, '\\w+')}$`)),
)

describe('the keys the code uses', () => {
  it('are all in the catalogue, and are sentences rather than groups of them', () => {
    expect(used.filter(({ key }) => !catalogue.has(key)).map(({ key, file }) => `${key} (${file})`)).toEqual([])
  })

  it('are all there is in the catalogue', () => {
    const asked = new Set(used.map(({ key }) => key))

    expect([...catalogue].filter((key) => !asked.has(key) && !patterns.some((pattern) => pattern.test(key)))).toEqual([])
  })
})
