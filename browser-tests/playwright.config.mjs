import { defineConfig } from '@playwright/test'

export default defineConfig({
  webServer: { command: 'node server.mjs', url: 'http://127.0.0.1:4179' },
  use: { baseURL: 'http://127.0.0.1:4179' },
  projects: ['chromium', 'firefox', 'webkit'].map((browserName) => ({
    name: browserName,
    use: { browserName },
  })),
  reporter: process.env.BROWSER_GATE ? [['list'], ['./qualification.mjs']] : 'list',
  forbidOnly: true,
  retries: 0,
  workers: 3,
})
