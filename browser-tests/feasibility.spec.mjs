import { test, expect } from './test.mjs'

test('WEB-1 linked runtime, exact parser, live cancellation and drain', async ({ page }) => {
  const calls = []
  page.on('console', (m) => calls.push(m.text()))
  await page.goto('/')
  expect(await page.evaluate(() => [typeof process, typeof require, typeof Bun])).toEqual(
    Array(3).fill('undefined'),
  )
  expect(
    await page.evaluate(() => {
      const original = console.info
      const log = []
      console.info = (text) => {
        log.push(text)
        original.call(console, text)
      }
      try {
        globalThis.direct()
        return log.slice()
      } finally {
        console.info = original
      }
    }),
  ).toEqual(['direct'])
  const result = await page.evaluate(() => globalThis.qualify())
  expect(result).toEqual({
    exact: true,
    overflow: true,
    duplicate: true,
    position: true,
    rejected: true,
    cancelled: true,
    utc: expect.stringMatching(/^\d{4}-\d\d-\d\dT.*Z$/),
    json: '[1,2]',
    drained: true,
  })
  expect(calls).toContain('queued')
})
