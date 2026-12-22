import { build } from 'esbuild'
import { createServer } from 'node:http'
import { once } from 'node:events'
import { gzipSync } from 'node:zlib'
import assert from 'node:assert/strict'

export function bundleSize(result, entry, exports) {
  const outputs = Object.values(result.metafile.outputs)
  assert.equal(outputs.length, 1, 'expected one self-contained application')
  const [file] = outputs
  assert.equal(file.entryPoint, entry)
  assert.deepEqual(file.exports.sort(), exports.slice().sort())
  assert.equal(file.imports.length, 0)
  assert.equal(result.outputFiles.length, 1)
  const code = result.outputFiles[0].contents
  assert.ok(code.length > 0 && file.bytes === code.length)
  return { raw: code.length, gzip: gzipSync(code, { level: 9 }).length }
}

export async function bundle(entry, exports) {
  const result = await build({
    entryPoints: [entry],
    write: false,
    metafile: true,
    bundle: true,
    minify: true,
    platform: 'browser',
    format: 'esm',
  })
  return {
    size: bundleSize(result, entry, exports),
    code: result.outputFiles[0].contents,
    warnings: result.warnings.length,
  }
}

export function bucketFor(inputPath, entryDir) {
  const npm = inputPath.match(/(?:^|\/)node_modules\/(@[^/]+\/[^/]+|[^/]+)(?:\/|$)/)
  if (npm) return 'node_modules/' + npm[1]
  const prefix = entryDir ? entryDir + '/' : ''
  const rel = prefix && inputPath.startsWith(prefix) ? inputPath.slice(prefix.length) : inputPath
  if (/^internal-[^/]+\.js$/.test(rel)) return 'scalajs.internal'
  const base = rel.replace(/\.js$/, '')
  if (base === 'main' || !base.includes('.')) return 'acme'
  const parts = base.split('.')
  if (parts.length <= 2 || /^[-$_]/.test(parts[1])) return parts[0]
  return parts[0] + '.' + parts[1]
}

export function attributeResult(result, entry, exports) {
  const size = bundleSize(result, entry, exports)
  const [file] = Object.values(result.metafile.outputs)
  const slash = entry.lastIndexOf('/')
  const entryDir = slash >= 0 ? entry.slice(0, slash) : ''
  const totals = new Map()
  let moduleCount = 0
  for (const [path, info] of Object.entries(file.inputs)) {
    const bytes = info.bytesInOutput
    if (bytes > 0) {
      moduleCount++
      const bucket = bucketFor(path, entryDir)
      totals.set(bucket, (totals.get(bucket) ?? 0) + bytes)
    }
  }
  const packages = Array.from(totals.entries())
    .map(([name, bytes]) => ({ name, bytes, share: bytes / size.raw }))
    .sort((a, b) => b.bytes - a.bytes || (a.name < b.name ? -1 : a.name > b.name ? 1 : 0))
  return { totalRaw: size.raw, totalGzip: size.gzip, moduleCount, packages }
}

export async function attribute(entry, exports) {
  const result = await build({
    entryPoints: [entry],
    write: false,
    metafile: true,
    bundle: true,
    minify: true,
    platform: 'browser',
    format: 'esm',
  })
  return attributeResult(result, entry, exports)
}

export async function measureStartup(engine, prodCode, trials = 10, warmup = 2) {
  const server = createServer((req, res) => {
    res.setHeader('Cache-Control', 'no-store')
    if (req.url === '/') {
      res.setHeader('Content-Type', 'text/html')
      res.end('<!doctype html><link rel="icon" href="data:,">')
    } else if (req.url === '/app.js') {
      res.setHeader('Content-Type', 'application/javascript')
      res.end(prodCode)
    } else if (req.url === '/private/acme.toml') {
      res.setHeader('Content-Type', 'text/plain')
      res.end('server.port=8080\n')
    } else {
      res.writeHead(404)
      res.end()
    }
  })
  server.listen(0, '127.0.0.1')
  await once(server, 'listening')
  try {
    const url = 'http://127.0.0.1:' + server.address().port
    const browser = await engine.launch()
    try {
      const samples = []
      for (let i = 0; i < warmup + trials; i++) {
        const context = await browser.newContext()
        try {
          const page = await context.newPage()
          const errors = []
          page.on('pageerror', (e) => errors.push(e.name))
          await page.goto(url)
          const sample = await page.evaluate(async () => {
            const t0 = performance.now()
            const api = await import('/app.js')
            const t1 = performance.now()
            const out = await api.runAcme(false, false)
            const t2 = performance.now()
            const loadMs = t1 - t0
            const firstRunMs = t2 - t1
            return {
              loadMs,
              firstRunMs,
              totalMs: loadMs + firstRunMs,
              port: out?.port,
              origin: out?.origin,
            }
          })
          assert.deepEqual(errors, [], 'startup pageerror')
          if (i >= warmup) samples.push(sample)
        } finally {
          await context.close()
        }
      }
      return samples
    } finally {
      await browser.close()
    }
  } finally {
    server.close()
  }
}

export async function withPage(engine, code, run) {
  let text = ''
  const server = createServer((req, res) => {
    if (req.url === '/') {
      res.setHeader('Content-Type', 'text/html')
      res.end(
        '<!doctype html><link rel="icon" href="data:,"><script type="module">import * as api from "/app.js"; window.api = api</script>',
      )
    } else if (req.url === '/app.js') {
      res.setHeader('Content-Type', 'application/javascript')
      res.end(code)
    } else if (req.url === '/private/acme.toml') {
      res.setHeader('Cache-Control', 'no-store')
      res.end(text)
    } else {
      res.writeHead(404)
      res.end()
    }
  })
  server.listen(0, '127.0.0.1')
  await once(server, 'listening')
  try {
    const browser = await engine.launch()
    try {
      const page = await browser.newPage()
      const errors = []
      page.on('pageerror', (e) => errors.push(e.name))
      const url = 'http://127.0.0.1:' + server.address().port
      const result = await run(
        page,
        url,
        (value) => {
          text = value
        },
        browser.version(),
      )
      assert.deepEqual(errors, [])
      return result
    } finally {
      await browser.close()
    }
  } finally {
    server.close()
  }
}
