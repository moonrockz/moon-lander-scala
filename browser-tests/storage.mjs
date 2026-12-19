import { test as base, expect } from './test.mjs'
import { webkit } from '@playwright/test'

// WebKit disallows OPFS in private contexts. An empty userDataDir gives this
// test a fresh temporary profile that Playwright removes when the context closes.
export const test = base.extend({
  page: async ({ browserName, baseURL, page }, use) => {
    if (browserName !== 'webkit') return use(page)
    const context = await webkit.launchPersistentContext('', { baseURL })
    try {
      await use(context.pages()[0] ?? (await context.newPage()))
    } finally {
      await context.close()
    }
  },
})
export { expect }
