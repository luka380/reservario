import { defineConfig, devices } from '@playwright/test'
import { TIMEZONE } from '../deploy/seed/lib.mjs'

const PORT = process.env['WEB_PORT'] ?? '5173'

/**
 * The main flows, in a browser, against the running stack with its demo data.
 *
 * Nothing is mocked: these are here for what only shows when the browser, the gateway, the
 * services and Kafka are together. One worker, because the tests share one dining room.
 */
export default defineConfig({
  testDir: './e2e',
  // Makes the pictures in the README: SCREENSHOTS=1 npx playwright test screenshots
  testIgnore: process.env['SCREENSHOTS'] ? [] : ['**/screenshots.spec.ts'],
  fullyParallel: false,
  workers: 1,
  retries: 0,
  // Signing in is limited to five a minute, and a test may have to wait for that.
  timeout: 180_000,
  expect: { timeout: 15_000 },
  globalSetup: './e2e/global-setup.ts',
  reporter: [['list']],
  use: {
    ...devices['Desktop Chrome'],
    baseURL: `http://localhost:${PORT}`,
    viewport: { width: 1280, height: 800 },
    actionTimeout: 15_000,
    trace: 'retain-on-failure',
    screenshot: 'only-on-failure',
    locale: 'sr-Latn-RS',
    timezoneId: TIMEZONE,
  },
  webServer: {
    command: 'npm run dev',
    url: `http://localhost:${PORT}`,
    reuseExistingServer: true,
    timeout: 120_000,
  },
})
