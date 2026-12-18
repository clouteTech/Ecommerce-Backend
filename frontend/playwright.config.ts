import { defineConfig } from '@playwright/test'

// Real-browser tests against the running stack (gateway :8090, Mailpit :8025). Start the stack first.
export default defineConfig({
  testDir: './e2e',
  timeout: 60_000,
  workers: 1,
  expect: { timeout: 10_000 },   // the full stack (23 JVMs) shares one machine, so allow slower responses before a check fails
  reporter: [['list']],
  use: { baseURL: 'http://localhost:5173', headless: true, trace: 'retain-on-failure' },
  webServer: { command: 'npm run dev', url: 'http://localhost:5173', reuseExistingServer: true, timeout: 60_000 },
})