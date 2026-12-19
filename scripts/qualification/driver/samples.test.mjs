import assert from 'node:assert/strict'
import test from 'node:test'
import { gzipSync, gunzipSync } from 'node:zlib'
import { build } from 'esbuild'
import { bundleSize } from './page.mjs'
import {
  attempts,
  calibrate,
  check,
  checksum,
  differences,
  parseBaseline,
  summary,
  validate,
  workloads,
} from './samples.mjs'

test('production output must be complete and have only the public entry', async () => {
  const result = await build({
    stdin: { contents: 'export const runAcme=42' },
    metafile: true,
    write: false,
    bundle: true,
    format: 'esm',
  })
  const size = bundleSize(result, '<stdin>', ['runAcme'])
  const code = result.outputFiles[0].contents
  const gz = gzipSync(code, { level: 9 })
  assert.deepEqual(gunzipSync(gz), Buffer.from(code))
  assert.equal(size.raw, code.length)
  assert.equal(size.gzip, gz.length)
  assert.throws(() => bundleSize({ ...result, outputFiles: [] }, '<stdin>', ['runAcme']))
  const file = Object.values(result.metafile.outputs)[0]
  file.exports.push('test')
  assert.throws(() => bundleSize(result, '<stdin>', ['runAcme']))
  file.exports.pop()
  file.imports.push({ path: 'missing.js' })
  assert.throws(() => bundleSize(result, '<stdin>', ['runAcme']))
})
function sample(name, units = 1) {
  const operations = attempts(name, units)
  const s = { operations, ms: 12 }
  if (name.startsWith('depth'))
    return {
      ...s,
      reads: operations,
      lists: operations * (Number(name.slice(5)) + 1),
      origin: '/work/acme.toml',
    }
  const count = ['direct', 'bounded'].includes(name) ? operations : 0
  return {
    ...s,
    evaluations: count,
    delivered: count,
    admission: 11,
    checksum: checksum(operations),
  }
}
function report() {
  const conditions = {
    os: 'Linux',
    cpu: 'x64',
    engine: 'chromium',
    node: '24',
    java: '25',
    scala: '3',
    scalaJS: '1',
    sbt: '2',
    toml: '1.9.1',
    workloadSha256: 'a'.repeat(64),
    playwright: '1',
    esbuild: '0.28',
    mode: 'esm',
    workload: 'v1',
  }
  const runs = {}
  for (const id of workloads) {
    const samples = Array.from({ length: 30 }, () => sample(id))
    runs[id] = {
      units: 1,
      samples,
      msPerOperation: summary(samples),
      ...(id === 'bounded' ? { admissionPerOperation: summary(samples, 'admission') } : {}),
    }
  }
  return {
    format: 1,
    revision: 'f'.repeat(40),
    quantum: 0.1,
    conditions,
    size: { raw: 50, gzip: 38 },
    runs,
  }
}
test('reject wrong origins, missing events, eager evaluations, bad checksums and impossible queues', () => {
  for (const [name, edit] of [
    ['depth4', { origin: 'other' }],
    ['depth0', { reads: 0 }],
    ['depth16', { lists: 1 }],
    ['filtered', { evaluations: 1 }],
    ['none', { checksum: 99 }],
    ['direct', { delivered: 999 }],
    ['bounded', { admission: 15 }],
  ]) {
    assert.throws(() => check(name, 1, { ...sample(name), ...edit }))
  }
  assert.throws(() => attempts('bounded', 128))
})
test('calibrate admission and total duration, enforce frozen units and a bounded search', async () => {
  const run = async (u) => ({ ...sample('bounded', u), admission: u * 3, ms: u * 7 })
  assert.equal(await calibrate('bounded', 0.1, run), 4)
  await assert.rejects(calibrate('bounded', 0.1, run, 1), /below resolution/)
  await assert.rejects(
    calibrate('direct', 0.1, async (u) => ({ ...sample('direct', u), ms: 0 })),
    /exhausted/,
  )
  await assert.rejects(calibrate('direct', 0, run), /timer/)
})
test('normalize before computing median and nearest-rank p95', () => {
  const samples = Array.from({ length: 30 }, (_, i) => ({ ms: (i + 1) * 2, operations: 2 }))
  assert.deepEqual(summary(samples.reverse()), { median: 15.5, p95: 29 })
})
test('reject invalid records before replacing a baseline and retain mismatched conditions', () => {
  const baseline = report()
  const raw = JSON.stringify(baseline)
  for (const ms of [0, -1, NaN, Infinity]) {
    const next = report()
    next.runs.none.samples[0].ms = ms
    assert.throws(() => differences(baseline, next), /duration/)
  }
  const short = report()
  short.runs.direct.samples.pop()
  assert.throws(() => validate(short))
  for (const field of ['engine', 'workload', 'mode']) {
    const next = report()
    next.conditions[field] = 'different'
    assert.deepEqual(differences(baseline, next), [field])
  }
  assert.equal(JSON.stringify(baseline), raw)
})

test('an explicit baseline must contain a complete measurement report', () => {
  for (const raw of ['null', 'false', '0', '""', '{}']) assert.throws(() => parseBaseline(raw))
  const baseline = report()
  assert.deepEqual(parseBaseline(JSON.stringify(baseline)), baseline)
  for (const field of ['toml', 'workloadSha256']) {
    const partial = report()
    delete partial.conditions[field]
    assert.throws(() => parseBaseline(JSON.stringify(partial)))
  }
})
