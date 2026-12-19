import { test as base, expect } from './test.mjs'
import { randomUUID } from 'node:crypto'
import { webkit } from '@playwright/test'

// WebKit disallows OPFS in private contexts. An empty userDataDir gives this
// test a fresh temporary profile that Playwright removes when the context closes.
export const test = base.extend({
  // On macOS even separate temporary WebKit profiles can see the same origin storage.
  storageId: async ({ page }, use) => {
    const id = 'test-' + randomUUID()
    await use(id)
    // Restore the native storage methods after fault injection. Remove only
    // this test's workspace and store namespaces, including its reload peer.
    await page.goto('/')
    await page.evaluate(async (id) => {
      const root = await navigator.storage.getDirectory()
      const remove = async (parent, name) => {
        try {
          await parent.removeEntry(name, { recursive: true })
        } catch (error) {
          if (error.name !== 'NotFoundError') throw error
        }
      }
      await remove(root, id)
      for await (const [name, dir] of root.entries()) {
        if (name === 'moon-lander') {
          await remove(dir, id)
          await remove(dir, id + '-second')
        }
      }
    }, id)
  },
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
