import {createServer} from 'node:http'
import {readFileSync} from 'node:fs'
import {gzipSync} from 'node:zlib'

const app = gzipSync(readFileSync('dist/app.js'))
const routes = new Map([
  ['/acme.toml', '[server]\nport=8080\n'],
  ['/types.toml', 'large=9007199254740993\nmin=-9223372036854775808\nmax=9223372036854775807\n"a.b"=1\na.b=2\n[profiles]\nactive=["metrics"]\n'],
  ['/bad.toml','[server]\nport = ]'],
])
createServer((req,res) => {
  const path = new URL(req.url,'http://localhost').pathname
  if (path === '/') {
    res.setHeader('Content-Type','text/html')
    return res.end('<!doctype html><link rel="icon" href="data:,"><script type="module" src="/app.js"></script>')
  }
  if (path === '/app.js') {
    res.writeHead(200,{'content-type':'text/javascript','content-encoding':'gzip'})
    return res.end(app)
  }
  if (path === '/slow') {
    res.writeHead(200)
    res.write('pending')
    return
  }
  if (!routes.has(path)) res.statusCode = 404
  res.end(routes.get(path))
}).listen(4179,'127.0.0.1')
