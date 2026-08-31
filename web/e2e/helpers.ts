import { expect, type Page } from '@playwright/test'

export async function expectSignedIn(page: Page) {
  await expect(page.getByRole('button', { name: 'Odjava' })).toBeVisible({ timeout: 20_000 })
}

/** Today, in the restaurant's own calendar rather than the runner's. */
export function today(): string {
  const now = new Date(new Date().toLocaleString('en-US', { timeZone: 'Europe/Belgrade' }))
  return `${now.getFullYear()}-${String(now.getMonth() + 1).padStart(2, '0')}-${String(now.getDate()).padStart(2, '0')}`
}
