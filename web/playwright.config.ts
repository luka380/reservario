import { defineConfig, devices } from '@playwright/test'

/**
 * Two flows, against the real stack.
 *
 * Not mocked. The point of these is to catch what unit and integration tests cannot: the
 * gateway, the services, the contracts and the browser disagreeing with one another. Every
 * bug this phase found in the services was found this way.
 */
export default defineConfig({
  testDir: './e2e',
  // The screenshot generator is opt-in: `--grep @screenshots`.
  grepInvert: process.env['SCREENSHOTS'] ? undefined : /@screenshots/,
  fullyParallel: false,
  workers: 1,
  retries: 0,
  // Generous, because signing in can legitimately wait out the five-a-minute limit on
  // /auth/login once per run rather than fail on it.
  timeout: 150_000,
  expect: { timeout: 15_000 },
  globalSetup: './e2e/global-setup.ts',
  reporter: [['list']],
  use: {
    baseURL: process.env['E2E_BASE_URL'] ?? 'http://localhost:5173',
    trace: 'retain-on-failure',
    screenshot: 'only-on-failure',
    locale: 'sr-RS',
    timezoneId: 'Europe/Belgrade',
  },
  projects: [
    // Tablet-first, because that is what the staff screens are designed against.
    { name: 'staff', use: { ...devices['Desktop Chrome'], viewport: { width: 1280, height: 800 } } },
  ],
  webServer: {
    command: 'npm run dev',
    url: 'http://localhost:5173',
    reuseExistingServer: true,
    timeout: 120_000,
  },
})
