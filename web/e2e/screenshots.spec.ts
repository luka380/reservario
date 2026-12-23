import type { Page } from '@playwright/test'
import { SLUG } from './accounts'
import { day } from './api'
import { test } from './fixtures'

/** The pictures in the README, from freshly seeded data (./scripts/demo.sh --fresh). */
const PHONE = { width: 390, height: 760 }
test.use({ viewport: { width: 1280, height: 900 } })

async function picture(page: Page, name: string) {
  // Not until the network is quiet: the floor keeps a connection open.
  await page.waitForTimeout(2000)
  await page.screenshot({ path: `../docs/images/${name}.png`, animations: 'disabled' })
}

async function chooseTime(page: Page) {
  await page.goto(`/r/${SLUG}/rezervacija?datum=${day(3)}&gostiju=2`)
  await page.getByRole('button', { name: /^\d\d:\d\d$/ }).first().waitFor()
}

test('the guest side', async ({ page }) => {
  await chooseTime(page)
  await picture(page, 'booking')
  await page.setViewportSize(PHONE)
  await chooseTime(page)
  await picture(page, 'phone-booking')
})

test('the restaurant side', async ({ as }) => {
  const page = await as('owner')
  await page.setViewportSize({ width: 1280, height: 900 })
  await page.goto(`/sala/${SLUG}`)
  await page.locator('.unit').first().waitFor()
  await picture(page, 'floor')

  await page.getByRole('button', { name: 'Zauzet' }).first().click()
  await page.locator('button.button--primary', { hasText: 'RSD' }).first().click()
  await page.waitForURL(/\/sto\//)
  await picture(page, 'till')

  await page.goto(`/uprava/${SLUG}/raspored`)
  await page.getByRole('tab').nth(1).click()
  await picture(page, 'schedule')

  await page.goto(`/uprava/${SLUG}/jelovnik`)
  await page.locator('main li button').first().waitFor()
  await picture(page, 'menu')

  await page.goto(`/uprava/${SLUG}/istorija`)
  await picture(page, 'history')

  await page.setViewportSize(PHONE)
  await page.goto(`/sala/${SLUG}`)
  await page.locator('.unit').first().waitFor()
  await picture(page, 'phone-floor')
})
