import { test, expect } from './storage.mjs'

test('Persistence remounts exact files and isolates namespaces', async ({ page, storageId }) => {
  await page.goto('/')
  expect(
    await page.evaluate(async (namespace) => {
      const first = await openStore(namespace, '/state')
      const second = await openStore(namespace + '-second', '/state')
      return [
        await first.save('acme.toml', 'server.port=1'),
        await second.save('acme.toml', 'server.port=2'),
        await first.save('Acme.toml', 'server.port=0'),
        await first.save('a/config.toml', 'x=1'),
        await first.save('A/config.toml', 'x=2'),
        await first.remove('a'),
        (await openStore(namespace.toUpperCase(), '/other')).error,
        (await openStore('../bad', '/state')).error,
      ]
    }, storageId),
  ).toEqual([
    'saved',
    'saved',
    'InvalidMount',
    'saved',
    'InvalidMount',
    'false',
    'InvalidMount',
    'InvalidMount',
  ])
  await page.reload()
  expect(
    await page.evaluate(async (namespace) => {
      const a = await openStore(namespace, '/restored')
      const b = await openStore(namespace + '-second', '/state')
      return [
        await a.read(),
        await a.remove('acme.toml'),
        await a.remove('acme.toml'),
        await b.read(),
      ]
    }, storageId),
  ).toEqual(['Whole(1) /restored/acme.toml', 'true', 'false', 'Whole(2) /state/acme.toml'])
})

test('Serialization protects another save across handles and keeps quota failures', async ({
  page,
  storageId,
}) => {
  await page.goto('/')
  const result = await page.evaluate(async (namespace) => {
    const a = await openStore(namespace, '/state')
    const b = await openStore(namespace, '/restored')
    const files = FileSystemFileHandle.prototype
    const dirs = FileSystemDirectoryHandle.prototype
    const original = files.createWritable
    const remove = dirs.removeEntry
    const order = []
    let unblock, signal
    const entered = new Promise((resolve) => {
      signal = resolve
    })
    const blocked = new Promise((resolve) => {
      unblock = resolve
    })
    const quota = () => {
      throw new DOMException('private', 'QuotaExceededError')
    }
    let first = true
    files.createWritable = async function (...args) {
      if (first) {
        first = false
        order.push('first')
        signal()
        await blocked
        quota()
      }
      order.push('second')
      return original.apply(this, args)
    }
    dirs.removeEntry = async function (...args) {
      order.push('remove')
      return remove.apply(this, args)
    }
    const failed = a.save('acme.toml', 'server.port=1')
    await entered
    const other = b.save('acme.toml', 'server.port=2')
    unblock()
    const results = [await failed, await other, await a.read()]
    files.createWritable = async () => ({
      write: async () => {},
      close: async () => quota(),
      abort: async () => {},
    })
    const replace = await a.save('acme.toml', 'server.port=3')
    dirs.removeEntry = async () => {
      throw new Error('private')
    }
    const leftover = await a.save('fresh.toml', 'server.port=4')
    files.createWritable = original
    dirs.removeEntry = remove
    return { order, results, replace, leftover, retained: await b.read() }
  }, storageId)
  expect(result.order).toEqual(['first', 'remove', 'second'])
  expect(result.results).toEqual([
    'Quota(/state/acme.toml,false,WriteFile)',
    'saved',
    'Whole(2) /state/acme.toml',
  ])
  expect(result.replace).toBe('Quota(/state/acme.toml,false,WriteFile)')
  expect(result.leftover).toBe('Quota(/state/fresh.toml,true,WriteFile)')
  expect(result.retained).toBe('Whole(2) /restored/acme.toml')
})

test('Ownership uncertainty leaves data in place and unavailable storage fails safely', async ({
  page,
  storageId,
}) => {
  await page.goto('/')
  const errors = await page.evaluate(async (namespace) => {
    const store = await openStore(namespace, '/state')
    let removed = false
    const files = FileSystemFileHandle.prototype
    const dirs = FileSystemDirectoryHandle.prototype
    const original = files.isSameEntry
    files.createWritable = async () => {
      files.isSameEntry = async () => false
      throw new DOMException('private', 'QuotaExceededError')
    }
    dirs.removeEntry = async () => {
      removed = true
    }
    const uncertain = await store.save('acme.toml', 'server.port=1')
    files.isSameEntry = original
    Object.defineProperty(navigator.storage, 'getDirectory', {
      value: undefined,
      configurable: true,
    })
    const unsupported = await openStore('other', '/state')
    Object.defineProperty(navigator.storage, 'getDirectory', {
      value: async () => {
        throw new DOMException('private', 'NotAllowedError')
      },
    })
    const denied = await openStore('other', '/state')
    return [removed, uncertain, unsupported.error, denied.error]
  }, storageId)
  expect(errors).toEqual([
    false,
    'Quota(/state/acme.toml,true,WriteFile)',
    'Unsupported(/state,OpenStore)',
    'Denied(/state,OpenStore)',
  ])
})
