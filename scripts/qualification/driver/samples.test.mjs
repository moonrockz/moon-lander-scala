import assert from 'node:assert/strict'
import test from 'node:test'
import { gzipSync, gunzipSync } from 'node:zlib'
import { build } from 'esbuild'
import { attributeResult, bucketFor, bundleSize } from './page.mjs'
import {
  attempts,
  calibrate,
  check,
  checkStartup,
  checksum,
  differences,
  parseBaseline,
  startupSummary,
  summary,
  validate,
  validateAttribution,
  validateStartup,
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

test('bucketFor and attributeResult deterministically aggregate non-zero packages', async () => {
  assert.equal(bucketFor('node_modules/smol-toml/dist/index.js', 'attribution'), 'node_modules/smol-toml')
  assert.equal(bucketFor('node_modules/@scope/pkg/index.js', 'attribution'), 'node_modules/@scope/pkg')
  assert.equal(bucketFor('attribution/internal-abc123.js', 'attribution'), 'scalajs.internal')
  assert.equal(bucketFor('attribution/main.js', 'attribution'), 'acme')
  assert.equal(bucketFor('attribution/-Acme$.js', 'attribution'), 'acme')
  assert.equal(bucketFor('attribution/kyo.-Schema.js', 'attribution'), 'kyo')
  assert.equal(bucketFor('attribution/kyo.bug$.js', 'attribution'), 'kyo')
  assert.equal(bucketFor('attribution/kyo.bug$-Kyo-Bug-Exception.js', 'attribution'), 'kyo')
  assert.equal(bucketFor('attribution/kyo.async$concurrency$default$.js', 'attribution'), 'kyo')
  assert.equal(bucketFor('attribution/pprint.package$.js', 'attribution'), 'pprint')
  assert.equal(bucketFor('attribution/moonrockz.lander.logging.-Session.js', 'attribution'), 'moonrockz.lander')

  const result = await build({
    stdin: { contents: 'export const runAcme=42' },
    metafile: true,
    write: false,
    bundle: true,
    format: 'esm',
  })
  const attr = attributeResult(result, '<stdin>', ['runAcme'])
  validateAttribution(attr)
  assert.equal(attr.moduleCount, 1)
  assert.equal(attr.packages.length, 1)
  assert.equal(attr.packages[0].name, 'acme')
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

function startupSample(i = 0) {
  const loadMs = 10 + i
  const firstRunMs = 5 + i * 0.5
  return {
    loadMs,
    firstRunMs,
    totalMs: loadMs + firstRunMs,
    port: 8080,
    origin: '/defaults/acme.toml',
  }
}

function report(format = 2) {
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
    workload: format === 2 ? 'v2' : 'v1',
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
  if (format === 1) {
    return {
      format: 1,
      revision: 'f'.repeat(40),
      quantum: 0.1,
      conditions,
      size: { raw: 50, gzip: 38 },
      runs,
    }
  }
  const startupSamples = Array.from({ length: 10 }, (_, i) => startupSample(i))
  return {
    format: 2,
    revision: 'f'.repeat(40),
    quantum: 0.1,
    conditions,
    size: {
      raw: 50,
      gzip: 38,
      warnings: 0,
      attribution: {
        totalRaw: 50,
        totalGzip: 38,
        moduleCount: 2,
        packages: [
          { name: 'moonrockz.lander', bytes: 30, share: 30 / 50 },
          { name: 'kyo', bytes: 20, share: 20 / 50 },
        ],
      },
    },
    startup: {
      trials: 10,
      samples: startupSamples,
      loadMs: startupSummary(startupSamples, 'loadMs'),
      firstRunMs: startupSummary(startupSamples, 'firstRunMs'),
      totalMs: startupSummary(startupSamples, 'totalMs'),
    },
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

test('validate cold startup samples and attribution invariants', () => {
  for (const edit of [
    { port: 9090 },
    { origin: 'other' },
    { loadMs: 0 },
    { firstRunMs: -1 },
    { totalMs: 999 },
  ]) {
    assert.throws(() => checkStartup({ ...startupSample(), ...edit }))
  }
  const r = report()
  validateStartup(r.startup)
  r.startup.samples.pop()
  assert.throws(() => validateStartup(r.startup))

  const badAttr = report().size.attribution
  badAttr.packages.reverse()
  assert.throws(() => validateAttribution(badAttr))
  assert.throws(() => validateAttribution(null))
  assert.throws(() =>
    validateAttribution({ totalRaw: 50, totalGzip: 38, moduleCount: 1, packages: [] }),
  )
  assert.throws(() =>
    validateAttribution({
      totalRaw: -50,
      totalGzip: 38,
      moduleCount: 1,
      packages: [{ name: 'kyo', bytes: 10, share: 0.2 }],
    }),
  )
  assert.throws(() =>
    validateAttribution({
      totalRaw: 50,
      totalGzip: 38,
      moduleCount: 1,
      packages: [{ name: 'kyo', bytes: -1, share: -1 / 50 }],
    }),
  )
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
  const legacy = report(1)
  assert.throws(() => validate(legacy), /incompatible report format/)
  assert.deepEqual(parseBaseline(JSON.stringify(legacy)), legacy)
  assert.ok(differences(legacy, baseline).includes('format'))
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
