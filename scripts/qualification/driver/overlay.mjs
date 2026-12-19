// Use the independent J1.8 workspace adapter, never the measured production bundle.
import assert from 'node:assert/strict'
import { chromium, firefox, webkit } from '@playwright/test'
import { readFileSync, writeFileSync } from 'node:fs'
import { withPage } from './page.mjs'

const app = readFileSync(process.argv[2])
const passed = []
for (const engine of [chromium, firefox, webkit]) {
  await withPage(engine, app, async (page, url) => {
    await page.goto(url)
    const [enabled, disabled] = await page.evaluate(async () => {
      const files = {
        'acme.toml': new File(['server.port=8080'], 'base'),
        'acme.local.toml': new File(['server.port=9090\nprofiles.active=["metrics"]'], 'local'),
        'acme.profile.metrics.toml': new File(['invalid'], 'forbidden'),
      }
      return [await workspace(files, null, false, null), await workspace(files, null, true, null)]
    })
    assert.match(
      enabled.error,
      /Control\(\/workspace\/acme\.local\.toml,profiles,requires standard primary\)/,
    )
    assert.deepEqual(disabled.profiles, [])
    assert.equal(disabled.values.port, 9090)
    assert.equal(disabled.origins.port, '/workspace/acme.local.toml')
    console.log(engine.name(), 'overlay passed')
  })
  passed.push(engine.name())
}
writeFileSync('overlay.json', JSON.stringify(passed))
