import { defineConfig } from '@playwright/test'

export default defineConfig({
  projects: ['chromium','firefox','webkit'].map(browserName => ({
    name: browserName, use: { browserName }
  })),
  forbidOnly: true,
  retries: 0,
  workers: 3
})
