import { readFileSync } from 'node:fs'
import { describe, expect, it } from 'vitest'

/**
 * Contrast, checked against the tokens themselves rather than against a screenshot.
 *
 * Every pair here is one that actually appears on screen: body text on its background, a
 * primary button's label on its fill, and each floor state's ink on its own colour. A
 * palette is easy to make pretty and hard to keep readable, and the pair that goes wrong is
 * always the one added last.
 *
 * WCAG AA is 4.5:1 for body text and 3:1 for large text and interface components.
 */
const AA_TEXT = 4.5
const AA_LARGE = 3

function tokens(scope: 'light' | 'dark'): Record<string, string> {
  const css = readFileSync('src/styles/tokens.css', 'utf8')
  const block = scope === 'light' ? /:root\s*\{([\s\S]*?)\n\}/ : /:root\.dark\s*\{([\s\S]*?)\n\}/
  const body = css.match(block)?.[1] ?? ''
  const found: Record<string, string> = {}
  for (const match of body.matchAll(/(--[\w-]+):\s*(#[0-9a-fA-F]{3,8})\s*;/g)) {
    found[match[1]!] = match[2]!
  }
  // The dark block only redefines what changes, so it inherits the rest.
  return scope === 'dark' ? { ...tokens('light'), ...found } : found
}

function channel(component: number): number {
  const v = component / 255
  return v <= 0.03928 ? v / 12.92 : ((v + 0.055) / 1.055) ** 2.4
}

function luminance(hex: string): number {
  const full = hex.length === 4 ? `#${[...hex.slice(1)].map((c) => c + c).join('')}` : hex
  const [r, g, b] = [1, 3, 5].map((i) => parseInt(full.slice(i, i + 2), 16))
  return 0.2126 * channel(r!) + 0.7152 * channel(g!) + 0.0722 * channel(b!)
}

function ratio(a: string, b: string): number {
  const [light, dark] = [luminance(a), luminance(b)].sort((x, y) => y - x)
  return (light! + 0.05) / (dark! + 0.05)
}

/** [ink, background, minimum, what it is] */
const PAIRS: [string, string, number, string][] = [
  ['--c-text', '--c-bg', AA_TEXT, 'body text'],
  ['--c-text', '--c-surface', AA_TEXT, 'text on a panel'],
  ['--c-text-dim', '--c-bg', AA_TEXT, 'secondary text'],
  ['--c-text-dim', '--c-surface', AA_TEXT, 'secondary text on a panel'],
  ['--c-accent-text', '--c-accent', AA_TEXT, 'a primary button'],
  ['--c-danger', '--c-surface', AA_TEXT, 'a danger button'],
  ['--c-link', '--c-bg', AA_TEXT, 'a link'],
  ['--c-ok', '--c-surface', AA_LARGE, 'the live indicator'],
  ['--c-warn', '--c-surface', AA_LARGE, 'the reconnecting indicator'],
  ['--c-free-ink', '--c-free', AA_TEXT, 'a free table'],
  ['--c-held-ink', '--c-held', AA_TEXT, 'a held table'],
  ['--c-soon-ink', '--c-soon', AA_TEXT, 'a table reserved soon'],
  ['--c-seated-ink', '--c-seated', AA_TEXT, 'a seated table'],
  ['--c-bill-ink', '--c-bill', AA_TEXT, 'a table wanting its bill'],
  ['--c-blocked-ink', '--c-blocked', AA_TEXT, 'a blocked table'],
  ['--c-border-strong', '--c-bg', AA_LARGE, 'an input border'],
]

describe.each(['light', 'dark'] as const)('the %s palette', (scope) => {
  const palette = tokens(scope)

  it.each(PAIRS)('%s on %s is readable (%d:1) — %s', (ink, background, minimum, what) => {
    const inkValue = palette[ink]
    const backgroundValue = palette[background]
    expect(inkValue, `${ink} is not defined for the ${scope} palette`).toBeDefined()
    expect(backgroundValue, `${background} is not defined for the ${scope} palette`).toBeDefined()

    const measured = ratio(inkValue!, backgroundValue!)
    expect(measured, `${what}: ${ink} on ${background} is ${measured.toFixed(2)}:1`).toBeGreaterThanOrEqual(minimum)
  })
})
