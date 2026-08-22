// @ts-check
import { defineConfig, devices } from '@playwright/test';

/**
 * Browser tests.  Run on demand against the dev servers, which this
 * project always runs on the shifted ports (frontend 8100, backend 8101) so
 * they never clash with the other Kiss project on this machine.
 *
 *   cd playwright-tests
 *   npx playwright test --project=chromium        # fast pass
 *   npx playwright test                           # chromium + firefox
 *   SLOW_MO=400 npx playwright test --headed --project=chromium   # watch it
 *
 * @see https://playwright.dev/docs/test-configuration
 */
export default defineConfig({
  testDir: './tests',
  testMatch: '**/*.spec.js',
  /* Run tests in files in parallel */
  fullyParallel: true,
  /* Two workers share one dev backend; give assertions headroom over the 5s
     default so a momentarily busy server does not read as a failure. */
  expect: { timeout: 15000 },
  /* Fail the build on CI if you accidentally left test.only in the source code. */
  forbidOnly: !!process.env.CI,
  /* Retry failed tests to handle intermittent failures */
  retries: process.env.CI ? 2 : 1,
  /* Limit workers to avoid overwhelming the test server with parallel logins */
  workers: process.env.CI ? 1 : 2,
  reporter: 'html',
  use: {
    /* The dev frontend (shifted port; index.js pairs it to backend 8101). */
    baseURL: 'http://localhost:8100',
    /* Collect trace when retrying the failed test. */
    trace: 'on-first-retry',
    /* Slow down for visual debugging: SLOW_MO=500 npx playwright test --headed */
    launchOptions: {
      slowMo: parseInt(process.env.SLOW_MO) || 0,
    },
  },
  projects: [
    {
      name: 'chromium',
      use: { ...devices['Desktop Chrome'] },
    },
    {
      name: 'firefox',
      use: { ...devices['Desktop Firefox'] },
    },
  ],
});
