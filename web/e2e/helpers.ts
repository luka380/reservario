import { expect, type Page } from '@playwright/test'
import { ACCOUNTS } from './accounts'

export async function signIn(page: Page, who: keyof typeof ACCOUNTS) {
  const account = ACCOUNTS[who]
  await page.goto('/prijava')
  await page.getByLabel('Email').fill(account.email)
  await page.getByLabel('Lozinka').fill(account.password)
  await page.getByRole('button', { name: 'Prijavite se' }).click()
  // The header shows a name once the session is live, which is the honest signal that the
  // token is in memory rather than merely that the request returned.
  await expect(page.getByRole('button', { name: 'Odjava' })).toBeVisible()
}

/** Today, in the restaurant's own calendar rather than the runner's. */
export function today(): string {
  const now = new Date(new Date().toLocaleString('en-US', { timeZone: 'Europe/Belgrade' }))
  return `${now.getFullYear()}-${String(now.getMonth() + 1).padStart(2, '0')}-${String(now.getDate()).padStart(2, '0')}`
}
