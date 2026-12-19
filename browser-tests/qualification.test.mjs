import assert from 'node:assert/strict'
import { cases, complete } from './qualification.mjs'
const engines = ['chromium', 'firefox', 'webkit']
const results = engines.flatMap((engine) => cases.map((id) => ({ engine, id, status: 'passed' })))
assert(complete(engines, results))
assert(!complete(engines, []))
assert(
  !complete(
    engines,
    results.filter((row) => row.engine !== 'webkit'),
  ),
)
assert(!complete(engines, results.slice(1)))
for (const status of ['skipped', 'failed']) {
  assert(!complete(engines, [...results.slice(0, -1), { ...results.at(-1), status }]))
}

// All five consumers compile this exact source, including inputs and observations.
import { createHash } from 'node:crypto'
import { readFileSync } from 'node:fs'
const bundle = readFileSync(
  new URL('./cases/BrowserCases.scala', import.meta.url),
  'utf8',
).replaceAll('\r\n', '\n')
const digest = createHash('sha256').update(bundle).digest('hex')
assert.equal(
  digest,
  'b037a6bee6db54ae63a5e39f97702dfb477011c3950d92a27a04e94f4082e8fa',
  'review the browser case bundle before accepting changed evidence',
)
