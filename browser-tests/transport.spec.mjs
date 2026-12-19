import { test, expect } from './test.mjs'

test('Transport respects the manifest, budgets and cancellation', async ({ page }) => {
  await page.goto('/')
  const result = await page.evaluate(async () => {
    const requests = []
    const original = globalThis.fetch
    const released = []
    const release = ReadableStreamDefaultReader.prototype.releaseLock
    ReadableStreamDefaultReader.prototype.releaseLock = function () {
      released.push(requests.at(-1))
      return release.call(this)
    }
    globalThis.fetch = (url, opts) => {
      requests.push([new URL(url).pathname, opts.credentials, opts.redirect])
      return original(url, opts)
    }
    const run = (path, limit = 128, files = ['acme.toml'], signal = null) =>
      globalThis.hosted(location.origin + path, limit, files, signal)
    const before = new AbortController()
    before.abort()
    const refusals = await Promise.all([
      run('/bad'),
      run('/', 128, ['../escape']),
      run('/', 128, ['a', 'b', 'acme.toml']),
      run('/', 128, ['other.toml']),
      run('/', 128, ['acme.toml'], before.signal),
    ])
    const noReads = requests.length
    const length = new TextEncoder().encode('[server]\nport=8080\n').length
    const outcomes = []
    for (const limit of [length - 1, length, length + 1])
      outcomes.push(await run('/compressed/', limit))
    for (const path of ['denied', 'missing', 'redirect', 'invalid', 'wrong', 'broken'])
      outcomes.push(await run('/' + path + '/'))
    outcomes.push(await run('/live/', 4))
    const controller = new AbortController()
    globalThis.fetch = async (...args) => {
      const response = await original(...args)
      controller.abort()
      return response
    }
    const cancelled = await run('/live/', 128, ['acme.toml'], controller.signal)
    return { refusals, noReads, outcomes, cancelled, requests, released }
  })
  expect(result.noReads).toBe(0)
  expect(result.refusals).toEqual([
    'InvalidMount',
    'InvalidMount',
    expect.stringContaining('Budget'),
    expect.stringContaining('Missing'),
    expect.stringContaining('Aborted'),
  ])
  expect(result.outcomes).toEqual([
    expect.stringContaining('Budget'),
    '8080',
    '8080',
    expect.stringContaining('403'),
    expect.stringContaining('Missing'),
    expect.stringContaining('Transport'),
    expect.stringContaining('Transport'),
    expect.stringContaining('Decode'),
    expect.stringContaining('SourcePosition(2,8)'),
    expect.stringContaining('Budget'),
  ])
  expect(result.cancelled).toContain('Aborted')
  expect(JSON.stringify(result.outcomes)).not.toMatch(/sentinel|127\.0\.0\.1/)
  expect(
    result.requests.every(([, creds, redirect]) => creds === 'omit' && redirect === 'error'),
  ).toBe(true)
  expect(result.released.map(([path]) => path)).toContain('/invalid/acme.toml')
})

test('Cleanup preserves decode errors and stops live reads before lock release', async ({
  page,
}) => {
  await page.goto('/')
  const result = await page.evaluate(async () => {
    const order = []
    const controller = new AbortController()
    const remove = controller.signal.removeEventListener.bind(controller.signal)
    controller.signal.removeEventListener = (...args) => {
      order.push('remove')
      return remove(...args)
    }
    globalThis.fetch = async (_, { signal }) => {
      signal.addEventListener('abort', () => order.push('abort'))
      return {
        status: 200,
        ok: true,
        body: {
          getReader: () => ({
            read: async () => ({ done: false, value: new Uint8Array([255]) }),
            releaseLock() {
              order.push('release')
              throw new Error('private cleanup')
            },
          }),
        },
      }
    }
    const error = await globalThis.hosted(
      location.origin + '/',
      4,
      ['acme.toml'],
      controller.signal,
    )
    return { order, error }
  })
  expect(result.order).toEqual(['abort', 'release', 'remove'])
  expect(result.error).toBe('Transport(/defaults/acme.toml,ReadFile)')
})

test('Disconnect the live response after the byte budget is exceeded', async ({
  page,
  request,
}) => {
  await page.goto('/')
  const id = crypto.randomUUID()
  const result = await page.evaluate(
    (id) => globalThis.hosted(location.origin + '/transfer/' + id + '/', 4, ['acme.toml'], null),
    id,
  )
  expect(result).toContain('Budget')
  await expect.poll(async () => (await request.get('/stopped/' + id)).text()).toBe('true')
})
