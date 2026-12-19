import { test, expect } from '@playwright/test'
import { readFile } from 'node:fs/promises'

test('Acme binds explicit inputs once and logs only Count', async ({ page }) => {
  const events = []
  page.on('console', message => {
    if (message.type() === 'info') events.push(message)
  })
  await page.route('http://127.0.0.1/**', async route => {
    switch (new URL(route.request().url()).pathname) {
      case '/': return route.fulfill({contentType: 'text/html', body: '<script type="module" src="/app.js"></script>'})
      case '/app.js': return route.fulfill({contentType: 'text/javascript', body: await readFile('dist/app.js','utf8').catch(e => { if(e.code === 'ENOENT') return ''; throw e })})
      case '/acme.toml': return route.fulfill({body: '[server]\nport=8080\n'})
      default: return route.fulfill({status: 404})
    }
  })
  await page.goto('http://127.0.0.1/?ACME_SERVER__PORT=1111')
  expect(await page.evaluate(() => typeof globalThis.runAcme), 'missing configured page entry point').toBe('function')
  for (const [override, port, origin] of [[true,9090,'ACME_SERVER__PORT'],[false,8080,'/defaults/acme.toml']]) {
    expect(await page.evaluate(flag => globalThis.runAcme(flag), override)).toEqual({port, origin})
  }
  expect(events).toHaveLength(2)
  for (const message of events) {
    const args = await Promise.all(message.args().map(a => a.jsonValue()))
    expect(args).toEqual([expect.stringContaining('Loaded 1 settings'), {Count: 1}])
    expect(args[0]).not.toMatch(/8080|9090|SERVER__PORT|acme\.toml/)
  }
})
