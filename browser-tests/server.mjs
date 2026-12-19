import { createServer } from 'node:http'
import { readFileSync } from 'node:fs'
import { gzipSync } from 'node:zlib'

const app = gzipSync(readFileSync('dist/app.js'))
const routes = new Map([
  ['/defaults/acme.toml', 'server.port=7070'],
  ['/workspace/acme.toml', "server.host='workspace'"],
  ['/acme.toml', '[server]\nport=8080\n'],
  [
    '/types.toml',
    'large=9007199254740993\nmin=-9223372036854775808\nmax=9223372036854775807\n"a.b"=1\na.b=2\n[profiles]\nactive=["metrics"]\n',
  ],
  ['/bad.toml', '[server]\nport = ]'],
])
const closed = new Set()
createServer((req, res) => {
  const path = new URL(req.url, 'http://localhost').pathname
  if (path === '/') {
    res.setHeader('Content-Type', 'text/html')
    return res.end(
      '<!doctype html><link rel="icon" href="data:,"><script type="module" src="/app.js"></script>',
    )
  }
  if (path === '/app.js') {
    res.writeHead(200, { 'content-type': 'text/javascript', 'content-encoding': 'gzip' })
    return res.end(app)
  }
  if (path === '/slow') {
    res.writeHead(200)
    res.write('pending')
    return
  }
  if (path.startsWith('/stopped/')) return res.end(String(closed.has(path.split('/')[2])))
  if (path.startsWith('/transfer/')) {
    const id = path.split('/')[2]
    res.on('close', () => {
      closed.add(id)
      clearInterval(interval)
    })
    const interval = setInterval(() => res.write('12345678'), 20)
    return
  }
  if (path === '/compressed/acme.toml') {
    res.setHeader('Content-Encoding', 'gzip')
    return res.end(gzipSync(routes.get('/acme.toml')))
  }
  if (path === '/invalid/acme.toml') {
    res.write(Buffer.from([255]))
    return
  }
  if (path === '/live/acme.toml') {
    res.write('12345678')
    return
  }
  if (path === '/redirect/acme.toml') {
    res.writeHead(302, { location: '/acme.toml' })
    return res.end()
  }
  if (path === '/denied/acme.toml') {
    res.statusCode = 403
    return res.end('sentinel')
  }
  if (path === '/wrong/acme.toml') return res.end('server.port=true')
  if (path === '/broken/acme.toml') return res.end(routes.get('/bad.toml'))
  if (!routes.has(path)) res.statusCode = 404
  res.end(routes.get(path))
}).listen(4179, '127.0.0.1')
