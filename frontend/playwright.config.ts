import { defineConfig, devices } from '@playwright/test';

/**
 * End-to-end tests of the user interface against a running application. They create data, so run them
 * against the throwaway test copy: `python scripts/test_stack.py e2e` starts it, runs these tests with
 * E2E_BASE_URL set to it and deletes it. Validation split only.
 */
export default defineConfig({
  testDir: './e2e',
  testMatch: '**/*.e2e.ts',
  timeout: 60_000,
  workers: 1,
  reporter: [['list']],
  use: {
    // The test copy's address by default, never the development stack's.
    baseURL: process.env['E2E_BASE_URL'] ?? 'http://localhost:14200',
    trace: 'retain-on-failure',
  },
  projects: [{ name: 'desktop', use: { ...devices['Desktop Chrome'], viewport: { width: 1280, height: 900 } } }],
});
