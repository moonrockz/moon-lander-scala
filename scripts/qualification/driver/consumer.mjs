import assert from 'node:assert/strict'
import { bundle, withPage } from './page.mjs'
import { chromium, firefox, webkit } from '@playwright/test'
import { writeFileSync } from 'node:fs'

const { size, code } = await bundle('linked/main.js', ['runAcme'])
console.log('Acme production bytes', size)
const passed = []
for (const engine of [chromium, firefox, webkit]) {
  await withPage(engine, code, async (page, url, serve) => {
    const events = []
    page.on('console', (m) => events.push(m))
    for (const queued of [false, true]) {
      await page.goto(url)
      assert.deepEqual(await page.evaluate(() => [typeof process, typeof require, typeof Bun]), [
        'undefined',
        'undefined',
        'undefined',
      ])
      async function load(data, override = false) {
        serve('# secret-sentinel\nserver.port=' + data)
        return page.evaluate(([a, b]) => window.api.runAcme(a, b), [override, queued])
      }
      const syntax = await load(']')
      assert.equal(syntax.kind, 'syntax')
      assert.equal(syntax.source, '/defaults/acme.toml')
      assert.equal(syntax.line, 2)
      assert.ok(syntax.column > 0)
      const wrong = await load('true')
      assert.deepEqual(wrong, {
        kind: 'binding',
        path: 'server.port',
        source: '/defaults/acme.toml',
      })
      assert.doesNotMatch(JSON.stringify([syntax, wrong]), /secret-sentinel|private|127\.0\.0\.1/)
      assert.deepEqual(await load('8080', true), { port: 9090, origin: 'ACME_SERVER__PORT' })
      assert.deepEqual(await load('8080'), { port: 8080, origin: '/defaults/acme.toml' })
      assert.equal(events.length, 2)
      for (const m of events.splice(0)) {
        assert.equal(m.type(), 'info')
        const args = await Promise.all(m.args().map((a) => a.jsonValue()))
        assert.match(args[0], /^\S+ \[INF\] Loaded 1 settings$/)
        assert.deepEqual(args.slice(1), [{ Count: 1 }])
      }
      passed.push({ target: engine.name(), key: queued ? 'repair-queued' : 'repair-direct' })
      console.log(engine.name(), queued ? 'queued' : 'direct', 'repair passed')
    }
  })
}
writeFileSync('consumer.json', JSON.stringify({ size, passed }))
