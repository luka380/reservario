import { test as base, expect, type BrowserContext, type Page } from '@playwright/test'
import { ACCOUNTS, type Role } from './accounts'

/** Fills in the sign-in form, and waits a minute when there have been too many attempts. */
export async function signIn(page: Page, { email, password }: { email: string; password: string }) {
  // The page before it may have a field with the same name.
  await page.getByRole('heading', { name: 'Prijavi se' }).waitFor()
  for (;;) {
    await page.getByLabel('E-adresa').fill(email)
    await page.getByLabel('Lozinka', { exact: true }).fill(password)
    const [response] = await Promise.all([
      page.waitForResponse((answer) => answer.url().endsWith('/api/auth/login')),
      page.locator('main').getByRole('button', { name: 'Prijavi se' }).click(),
    ])
    if (response.status() !== 429) return
    await page.waitForTimeout(61_000)
  }
}

/**
 * One browser per person, signed in once.
 *
 * Not a saved cookie: a refresh token is good for one use, so a second browser with a copy of
 * it looks like a thief and signs both out.
 */
export const test = base.extend<object, { as: (role: Role) => Promise<Page> }>({
  as: [
    async ({ browser }, use) => {
      const contexts = new Map<Role, Promise<BrowserContext>>()
      const enter = async (role: Role) => {
        const context = await browser.newContext()
        const page = await context.newPage()
        await page.goto('/prijava')
        await signIn(page, ACCOUNTS[role])
        await expect(page.getByRole('button', { name: 'Odjavi se' })).toBeVisible()
        await page.close()
        return context
      }
      await use(async (role) => {
        if (!contexts.has(role)) contexts.set(role, enter(role))
        return (await contexts.get(role)!).newPage()
      })
      for (const context of contexts.values()) await (await context).close()
    },
    { scope: 'worker' },
  ],
})

export { expect }
