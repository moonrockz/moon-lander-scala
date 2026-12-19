import { test, expect } from './storage.mjs'

const files = {
  'acme.toml': "[server]\nhost='primary'\nport=1\nname='primary'",
  'acme.local.toml': "[server]\nhost='local'\nport=2",
  'acme.user.toml': 'server.port=3',
  'Acme.toml': 'invalid unrelated',
}
test('Workspace compares selected files and real read-only handles', async ({ page, storageId }) => {
  await page.goto('/')
  const requests = []
  page.on('request', (r) => requests.push(r.url()))
  await page.evaluate(() => {
    const input = document.createElement('input')
    input.type = 'file'
    input.multiple = true
    document.body.append(input)
  })
  await page.locator('input').setInputFiles(
    Object.entries(files).map(([name, text]) => ({
      name,
      mimeType: 'text/plain',
      buffer: Buffer.from(text),
    })),
  )
  const results = await page.evaluate(async (id) => {
    const selected = Object.fromEntries(
      Array.from(document.querySelector('input').files, (f) => [f.name, f]),
    )
    const root = await navigator.storage.getDirectory()
    const dir = await root.getDirectoryHandle(id, { create: true })
    // Discovery starts in src. A wrong-case file there must be ignored even
    // when the backing filesystem cannot store both spellings side by side.
    const src = await dir.getDirectoryHandle('src', { create: true })
    for (const [name, file] of Object.entries(selected)) {
      const parent = name === 'Acme.toml' ? src : dir
      const out = await (await parent.getFileHandle(name, { create: true })).createWritable()
      await out.write(await file.text())
      await out.close()
    }
    const reads = []
    const original = File.prototype.text
    File.prototype.text = function () {
      reads.push(this.name)
      return original.call(this)
    }
    const chosen = await workspace(selected, null, false, null)
    const mounted = await workspace({}, dir, false, null)
    const ambiguous = await workspace(
      { ...selected, '.acme/acme.toml': selected['acme.toml'] },
      null,
      false,
      null,
    )
    const denied = await workspace(
      {},
      {
        kind: 'directory',
        values: () => ({
          next: async () => {
            throw new DOMException('private', 'NotAllowedError')
          },
        }),
      },
      false,
      null,
    )
    const stale = await workspace(
      {
        ...selected,
        'acme.user.toml': {
          size: 0,
          text: async () => {
            throw new DOMException('private', 'NotFoundError')
          },
        },
      },
      null,
      false,
      null,
    )
    return { chosen, mounted, ambiguous, denied, reads, stale }
  }, storageId)
  expect(results.chosen).toEqual({
    values: { name: 'primary', host: 'local', port: 3 },
    profiles: [],
    origins: {
      name: '/workspace/acme.toml',
      host: '/workspace/acme.local.toml',
      port: '/workspace/acme.user.toml',
    },
    reports: ['/workspace/acme.toml', '/workspace/acme.local.toml', '/workspace/acme.user.toml'],
  })
  expect(results.mounted).toEqual(results.chosen)
  expect(results.reads).toEqual([
    ...Object.keys(files).slice(0, 3),
    ...Object.keys(files).slice(0, 3),
    ...Object.keys(files).slice(0, 2),
  ])
  expect(results.ambiguous.error).toContain('Ambiguous')
  expect(results.denied.error).toBe('Denied(/workspace,ListDir)')
  expect(results.stale.values.port).toBe(2)
  expect(requests).toEqual([])
})

test('Profiles use only active files and preserve explicit overrides', async ({ page }) => {
  await page.goto('/')
  const result = await page.evaluate(async () => {
    const file = (text) => new File([text], 'settings')
    const all = {
      'acme.toml': file(
        "server.host='base'\n[profiles]\ninclude=['common']\nactive=['production']\n[profiles.groups]\nproduction=['metrics']",
      ),
      'acme.profile.metrics.toml': file("server.host='profile'"),
      'acme.profile.unused.toml': file('invalid'),
    }
    const active = await workspace(all, null, false, null)
    const disabled = await workspace(all, null, true, null)
    const denied = await workspace(
      {
        ...all,
        'acme.profile.metrics.toml': {
          size: 0,
          text: async () => {
            throw new DOMException('secret', 'NotAllowedError')
          },
        },
      },
      null,
      false,
      null,
    )
    const orderedResult = await ordered(location.origin + '/')
    const abort = new AbortController()
    let release
    const late = new Promise((r) => {
      release = r
    })
    const cancelled = await workspace(
      {
        'acme.toml': {
          size: 1,
          text: () => {
            abort.abort()
            return late
          },
        },
      },
      null,
      false,
      abort.signal,
    )
    release('server.port=1234')
    return { active, disabled, denied, orderedResult, cancelled }
  })
  expect(result.active.profiles).toEqual(['common', 'production', 'metrics'])
  expect(result.active.values.host).toBe('profile')
  expect(result.active.origins.host).toBe('/workspace/acme.profile.metrics.toml')
  expect(result.disabled.values.host).toBe('base')
  expect(result.disabled.profiles).toEqual([])
  expect(result.denied.error).toBe('Denied(/workspace/acme.profile.metrics.toml,ReadFile)')
  expect(result.cancelled.error).toContain('Aborted')
  expect(result.orderedResult).toEqual({
    platform: 'Windows',
    cwd: '/workspace/src',
    values: { host: 'workspace', port: 9000 },
    profiles: [],
    origins: { host: '/workspace/acme.toml', port: 'none' },
    reports: ['/defaults/acme.toml', '/workspace/acme.toml', 'none'],
  })
})

test('Replay the same typed TOML bundle in the page', async ({ page }) => {
  await page.goto('/')
  expect(await page.evaluate(() => replay())).toEqual([
    'hosted-override',
    'local-user',
    'ambiguous',
    'selected-profile',
    'invalid-input',
    'environment',
  ])
})
