import { test as base, expect, type BrowserContext, type Page } from '@playwright/test'
import { ACCOUNTS } from './accounts'

type Role = keyof typeof ACCOUNTS

/**
 * One browser context per role, per worker, signed in once.
 *
 * Not `storageState`. Refresh tokens rotate: every restore spends the cookie and issues a
 * new one, so a second context replaying the *same* saved cookie presents a token that has
 * already been used — which identity-service correctly reads as theft and answers by
 * revoking the whole family. The suite would then sign itself out and blame the app.
 *
 * Keeping one live context per role lets the cookie rotate the way a real tab's does, and
 * signs in five times per run rather than once per test — which also stays under the
 * five-a-minute limit on `/auth/login` that exists to stop password guessing.
 */
const contexts = new Map<Role, Promise<BrowserContext>>()

/**
 * Signs in, waiting out the rate limiter rather than failing on it.
 *
 * `/auth/login` allows five attempts a minute per address, which is there to stop password
 * guessing — and from the outside a test suite signing in as five roles looks exactly like
 * one. The limiter is right; the suite is the impatient party, so it waits.
 */
async function signIn(page: Page, role: Role) {
  for (let attempt = 0; attempt < 4; attempt++) {
    await page.goto('/prijava')
    await page.getByLabel('Email').fill(ACCOUNTS[role].email)
    await page.getByLabel('Lozinka').fill(ACCOUNTS[role].password)

    // Read the response rather than guessing from the DOM: a 429 and a wrong password look
    // similar on screen and need opposite reactions.
    const [response] = await Promise.all([
      page.waitForResponse((r) => r.url().includes('/api/auth/login'), { timeout: 30_000 }),
      page.getByRole('button', { name: 'Prijavite se' }).click(),
    ])

    if (response.ok()) {
      await expect(page.getByRole('button', { name: 'Odjava' })).toBeVisible({ timeout: 20_000 })
      return
    }
    if (response.status() !== 429) {
      throw new Error(`sign-in as ${role} failed with ${response.status()}: ${await response.text()}`)
    }

    const retryAfter = Number(response.headers()['retry-after'] ?? 60)
    await page.waitForTimeout((retryAfter + 2) * 1000)
  }
  throw new Error(`sign-in as ${role} kept being rate limited`)
}

export const test = base.extend<object, { as: (role: Role) => Promise<Page> }>({
  as: [
    async ({ browser }, use) => {
      const open = async (role: Role): Promise<Page> => {
        if (!contexts.has(role)) {
          contexts.set(
            role,
            (async () => {
              const context = await browser.newContext({ viewport: { width: 1280, height: 800 } })
              const page = await context.newPage()
              await signIn(page, role)
              await page.close()
              return context
            })(),
          )
        }
        return (await contexts.get(role)!).newPage()
      }

      await use(open)

      for (const context of contexts.values()) await (await context).close()
      contexts.clear()
    },
    { scope: 'worker' },
  ],
})

export { expect }
