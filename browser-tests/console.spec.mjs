import { test, expect } from './test.mjs'

test('Console direct and queued calls preserve exact text and metadata', async ({ page }) => {
  await page.goto('/')
  const observed = []
  page.on('console', (message) => observed.push(message))
  const { direct, queued, reads, delivery } = await page.evaluate(async () => {
    const calls = []
    for (const method of ['debug', 'info', 'warn', 'error']) {
      const original = console[method].bind(console)
      console[method] = (...args) => {
        calls.push([method, ...args])
        original(...args)
      }
    }
    const reads = globalThis.logDirect()
    const direct = calls.splice(0)
    const delivery = await globalThis.logQueued()
    return { direct, queued: calls, reads, delivery }
  })
  expect(reads).toBe(8)
  expect(delivery).toEqual({ written: 8, success: true })
  const kinds = ['debug', 'debug', 'info', 'warn', 'error', 'error', 'info', 'info']
  for (const calls of [direct, queued]) {
    expect(calls.map((c) => c[0])).toEqual(kinds)
    expect(calls.map((c) => c.length)).toEqual([2, 2, 3, 2, 2, 2, 3, 3])
    expect(calls.map((c) => c[1].slice(25, 30))).toEqual([
      '[TRC]',
      '[DBG]',
      '[INF]',
      '[WRN]',
      '[ERR]',
      '[CRT]',
      '[INF]',
      '[INF]',
    ])
    expect(calls[2][1].slice(25)).toBe('[INF] 🌙\\x1b\\x0d\n    \t2')
    expect(calls[2][2]).toEqual({ Count: 2 })
    expect(calls[4][1].slice(25)).toBe('[ERR] failure\n    first\n    second')
    expect(calls[6][2].properties.Count).toBe(3)
    expect(calls[6][2].properties.duplicateProperties).toBe('user')
    expect(calls[6][2].duplicateProperties.Count).toEqual([1, 2, 3])
    expect(calls[7][2]).toEqual({ Box: { ok: true }, Bad: null, Items: [1, 2] })
  }
  expect(direct[0][1]).toBe('1970-01-01T00:00:00.000Z [TRC] trace')
  await expect.poll(() => observed.length).toBe(16)
  expect(observed.map((m) => m.type())).toEqual(
    [...kinds, ...kinds].map((k) => (k === 'warn' ? 'warning' : k)),
  )
  for (const [i, message] of observed.entries()) {
    const call = [...direct, ...queued][i]
    expect(message.args().length).toBe(call.length - 1)
    expect(await message.args()[0].jsonValue()).toBe(call[1])
  }
})

// The pinned scenario "Unsupported browser runtime" of `logging-sinks`.
test('Rendering works in a browser, and no process console or file is used', async ({ page }) => {
  await page.goto('/')
  const lines = []
  page.on('console', (message) => lines.push(message.text()))
  const result = await page.evaluate(() => globalThis.logRendered())
  expect(result.console).toBe('[00:00:00.000Z INF] Loaded 3\n')
  expect(result.text).toBe('1970-01-01T00:00:00.000Z [INF] Loaded 3\n')
  expect(JSON.parse(result.json).properties).toEqual([{ name: 'Count', value: 3 }])
  expect(result.accepted).toBe(0)
  // The destinations of Node.js load in the page, and each of them reports that it cannot write.
  expect(result.written).toBe(0)
  expect(result.faults).toHaveLength(2)
  expect(result.faults[0]).toContain('write failed for stderr: the console is not available')
  expect(result.faults[1]).toContain('create directory failed for files /logs/app.log.lock')
  expect(lines).toEqual([])
})
