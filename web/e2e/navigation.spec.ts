import type { Page } from '@playwright/test'
import { SLUG, type Role } from './accounts'
import { expect, test } from './fixtures'

const FLOOR = ['', '/rezervacije', '/gosti', '/racuni', '/danas'].map((page) => `/sala/${SLUG}${page}`)
const OFFICE = ['', '/raspored', '/sala', '/jelovnik', '/osoblje', '/istorija', '/podesavanja'].map((page) => `/uprava/${SLUG}${page}`)
const MINE = ['/', `/r/${SLUG}`, `/r/${SLUG}/rezervacija`, '/rezervacija', '/nalog', '/moji-restorani', '/moje-rezervacije', '/moje-smene', '/novi-restoran']
const OUTSIDE = ['/', `/r/${SLUG}`, `/r/${SLUG}/rezervacija`, '/rezervacija', '/prijava', '/registracija', '/zaboravljena-lozinka', '/nema-ovoga']

const REFUSED = 'Nemate ovlašćenje za ovo.'

/** Collects what the browser complains about while a page is used. */
function complaints(page: Page) {
  const heard: string[] = []
  page.on('console', (message) => message.type() === 'error' && heard.push(message.text()))
  page.on('pageerror', (error) => heard.push(error.message))
  return heard
}

async function settled(page: Page, path: string) {
  await page.goto(path)
  await expect(page.getByRole('heading', { level: 1 }).first()).toBeVisible()
  await expect(page.getByText('Učitavanje…')).toHaveCount(0)
}

/** A person may ask 300 times a minute, counted by the clock, and one tour takes two thirds of that. */
const nextMinute = (page: Page) => page.waitForTimeout(60_000 - (Date.now() % 60_000) + 1000)

for (const [width, height] of [
  [1280, 800],
  [390, 844],
] as const) {
  test(`every page fits a screen ${width} wide, and says nothing in the console`, async ({ as, browser }) => {
    test.slow()
    const visitor = await browser.newContext()
    const visits: [Page, string[]][] = [
      [await visitor.newPage(), OUTSIDE],
      [await as('owner'), [...MINE, ...FLOOR, ...OFFICE]],
    ]
    for (const [page, paths] of visits) {
      if (paths !== OUTSIDE) await nextMinute(page)
      await page.setViewportSize({ width, height })
      const heard = complaints(page)
      for (const path of paths) {
        await settled(page, path)
        const excess = await page.evaluate(() => document.documentElement.scrollWidth - document.documentElement.clientWidth)
        expect(excess, `${path} is wider than the screen`).toBeLessThanOrEqual(0)
      }
      expect(heard).toEqual([])
      await page.close()
    }
    await visitor.close()
  })
}

const SEES: [Role, string[], string[]][] = [
  ['manager', [`/uprava/${SLUG}/raspored`, `/sala/${SLUG}/racuni`], []],
  ['host', [`/sala/${SLUG}/rezervacije`, `/sala/${SLUG}/danas`], [`/uprava/${SLUG}/podesavanja`, `/sala/${SLUG}/racuni`]],
  ['server', [`/sala/${SLUG}`], [`/uprava/${SLUG}/jelovnik`]],
  ['guest', ['/moje-rezervacije'], [`/sala/${SLUG}`, `/uprava/${SLUG}`]],
]

for (const [role, open, shut] of SEES) {
  test(`the ${role} sees what is theirs and is told about the rest`, async ({ as }) => {
    const page = await as(role)
    for (const path of open) {
      await settled(page, path)
      await expect(page.getByText(REFUSED)).toHaveCount(0)
    }
    for (const path of shut) {
      await page.goto(path)
      await expect(page.getByText(REFUSED)).toBeVisible()
    }
    await page.close()
  })
}

test('somebody signed out is asked to sign in, and an unknown address says so', async ({ page }) => {
  await page.goto(`/sala/${SLUG}`)
  await expect(page).toHaveURL(/\/prijava$/)
  await page.goto('/nema-ovoga')
  await expect(page.getByRole('heading', { level: 1 })).toHaveText('Ove strane nema')
})

test('the language is switched and remembered', async ({ page }) => {
  await page.goto('/')
  await page.getByRole('button', { name: 'Jezik' }).click()
  await expect(page.getByRole('link', { name: 'Sign in' })).toBeVisible()
  await page.reload()
  await expect(page.getByRole('link', { name: 'Sign in' })).toBeVisible()
  await expect(page.locator('html')).toHaveAttribute('lang', 'en')
})
