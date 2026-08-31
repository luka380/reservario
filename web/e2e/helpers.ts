import { expect, type Page } from '@playwright/test'

export async function expectSignedIn(page: Page) {
  await expect(page.getByRole('button', { name: 'Odjava' })).toBeVisible({ timeout: 20_000 })
}

/**
 * A date in the restaurant's own calendar, [daysAhead] from now.
 *
 * Tomorrow rather than today for anything that books. A suite that assumes the restaurant is
 * open at the moment it runs passes in the afternoon and fails at midnight, and the failure
 * says nothing about the code.
 */
export function businessDate(daysAhead = 0): string {
  const now = new Date(new Date().toLocaleString('en-US', { timeZone: 'Europe/Belgrade' }))
  now.setDate(now.getDate() + daysAhead)
  return `${now.getFullYear()}-${String(now.getMonth() + 1).padStart(2, '0')}-${String(now.getDate()).padStart(2, '0')}`
}
