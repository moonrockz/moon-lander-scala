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
  return { size: bundleSize(result, entry, exports), code: result.outputFiles[0].contents }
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
