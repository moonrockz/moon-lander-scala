import assert from 'node:assert/strict'
import { isDeepStrictEqual } from 'node:util'

export const workloads = ['depth0', 'depth4', 'depth16', 'none', 'filtered', 'direct', 'bounded']
export const attempts = (name, units) => {
  assert.ok(
    workloads.includes(name) &&
      Number.isInteger(units) &&
      units >= 1 &&
      units <= 4096 &&
      (units & (units - 1)) === 0,
    'invalid multiplier',
  )
  const n = units * (name.startsWith('depth') ? 50 : 1000)
  assert.ok(name !== 'bounded' || n <= 64000, 'unsafe queue capacity')
  return n
}
export function checksum(n) {
  let sum = 0
  for (let i = 0; i < n; i++) sum = (Math.imul(sum, 31) + i) | 0
  return sum
}
export function check(name, units, sample, recorded = true) {
  const n = attempts(name, units)
  assert.equal(sample.operations, n, name + ' operations')
  const positive = (ms) =>
    assert.ok(Number.isFinite(ms) && (recorded ? ms > 0 : ms >= 0), name + ' invalid duration')
  positive(sample.ms)
  if (name.startsWith('depth')) {
    assert.equal(sample.lists, (Number(name.slice(5)) + 1) * n)
    assert.equal(sample.reads, n)
    assert.equal(sample.origin, '/work/acme.toml')
  } else {
    const delivered = ['direct', 'bounded'].includes(name) ? n : 0
    assert.equal(sample.evaluations, delivered, name + ' lazy evaluations')
    assert.equal(sample.delivered, delivered, name + ' deliveries')
    if (name === 'none') assert.equal(sample.checksum, checksum(n), 'no-log checksum')
    if (name === 'bounded') {
      positive(sample.admission)
      assert.ok(sample.admission <= sample.ms)
    }
  }
}
export function percentiles(values) {
  assert.ok(values.length > 0, 'empty sample series')
  const sorted = values.slice().sort((a, b) => a - b)
  const mid = Math.floor(sorted.length / 2)
  return {
    median: sorted.length % 2 ? sorted[mid] : (sorted[mid - 1] + sorted[mid]) / 2,
    p95: sorted[Math.ceil(0.95 * sorted.length) - 1],
  }
}
export function summary(samples, field = 'ms') {
  return percentiles(samples.map((s) => s[field] / s.operations))
}
export function startupSummary(samples, field) {
  return percentiles(samples.map((s) => s[field]))
}
export function checkStartup(sample) {
  assert.ok(sample && typeof sample === 'object', 'expected startup sample')
  assert.equal(sample.port, 8080, 'startup port')
  assert.equal(sample.origin, '/defaults/acme.toml', 'startup origin')
  for (const field of ['loadMs', 'firstRunMs', 'totalMs']) {
    const v = sample[field]
    assert.ok(Number.isFinite(v) && v > 0, 'startup invalid duration: ' + field)
  }
  assert.ok(
    Math.abs(sample.totalMs - (sample.loadMs + sample.firstRunMs)) <= 1e-9,
    'startup totalMs mismatch',
  )
}
export function validateAttribution(attr) {
  assert.ok(attr && typeof attr === 'object', 'expected size attribution')
  for (const n of [attr.totalRaw, attr.totalGzip, attr.moduleCount]) {
    assert.ok(Number.isSafeInteger(n) && n > 0, 'invalid attribution totals')
  }
  assert.ok(Array.isArray(attr.packages) && attr.packages.length > 0, 'empty attribution packages')
  let sum = 0
  for (let i = 0; i < attr.packages.length; i++) {
    const pkg = attr.packages[i]
    assert.ok(typeof pkg.name === 'string' && pkg.name.trim().length > 0, 'attribution package name')
    assert.ok(Number.isSafeInteger(pkg.bytes) && pkg.bytes > 0, 'attribution package bytes')
    assert.ok(
      Number.isFinite(pkg.share) &&
        pkg.share > 0 &&
        pkg.share <= 1 &&
        Math.abs(pkg.share - pkg.bytes / attr.totalRaw) <= 1e-12,
      'attribution package share',
    )
    if (i > 0) {
      const prev = attr.packages[i - 1]
      assert.ok(
        prev.bytes > pkg.bytes || (prev.bytes === pkg.bytes && prev.name.localeCompare(pkg.name) < 0),
        'attribution packages not deterministically sorted',
      )
    }
    sum += pkg.bytes
  }
  assert.ok(sum <= attr.totalRaw, 'attribution package bytes exceed totalRaw')
}
export function validateStartup(startup) {
  assert.ok(startup && typeof startup === 'object', 'expected startup section')
  assert.equal(startup.trials, 10, 'startup trials count')
  assert.ok(Array.isArray(startup.samples) && startup.samples.length === 10, 'startup samples')
  for (const sample of startup.samples) checkStartup(sample)
  for (const field of ['loadMs', 'firstRunMs', 'totalMs']) {
    assert.deepEqual(startup[field], startupSummary(startup.samples, field), 'startup ' + field)
  }
}
export async function calibrate(name, quantum, run, frozen) {
  assert.ok(Number.isFinite(quantum) && quantum > 0, 'timer did not advance')
  for (let i = 0; i < 5; i++) check(name, 1, await run(1), false)
  const floor = Math.max(20 * quantum, 5)
  for (let units = frozen ?? 1; units <= 4096; units *= 2) {
    const trials = []
    // Aim above the resolution floor on the first run to allow for host variance.
    const goal = frozen === undefined ? floor * 2 : floor
    for (let i = 0; i < 3; i++) {
      const s = await run(units)
      check(name, units, s, false)
      trials.push(s)
    }
    if (trials.every((s) => s.ms >= goal && (name !== 'bounded' || s.admission >= goal)))
      return units
    if (frozen !== undefined) throw new Error(name + ' baseline multiplier below resolution')
  }
  throw new Error(name + ' exhausted calibration')
}
function validateCore(report) {
  assert.ok(report && typeof report === 'object', 'expected a measurement report')
  assert.match(report.revision, /^[a-f0-9]{40}$/)
  assert.ok(Number.isFinite(report.quantum) && report.quantum > 0)
  for (const field of [
    'os',
    'cpu',
    'engine',
    'node',
    'java',
    'scala',
    'scalaJS',
    'sbt',
    'toml',
    'playwright',
    'esbuild',
    'mode',
    'workload',
  ]) {
    assert.ok(report.conditions?.[field]?.trim(), field)
  }
  assert.match(report.conditions.workloadSha256, /^[a-f0-9]{64}$/)
  for (const n of [report.size?.raw, report.size?.gzip]) {
    assert.ok(Number.isSafeInteger(n) && n > 0)
  }
  assert.deepEqual(Object.keys(report.runs).sort(), [...workloads].sort())
  for (const name of workloads) {
    const { units, samples, msPerOperation, admissionPerOperation } = report.runs[name]
    assert.equal(samples.length, 30)
    for (const sample of samples) check(name, units, sample)
    assert.deepEqual(msPerOperation, summary(samples))
    if (name === 'bounded') assert.deepEqual(admissionPerOperation, summary(samples, 'admission'))
  }
}
export function validate(report) {
  assert.ok(report && typeof report === 'object', 'expected a measurement report')
  if (report.format !== 2) {
    throw new Error(`incompatible report format: expected 2, got ${report.format}`)
  }
  validateCore(report)
  assert.ok(
    Number.isSafeInteger(report.size.warnings) && report.size.warnings >= 0,
    'size warnings count',
  )
  validateAttribution(report.size.attribution)
  validateStartup(report.startup)
}
export function parseBaseline(text) {
  const baseline = JSON.parse(text)
  assert.ok(baseline && typeof baseline === 'object', 'expected a measurement report')
  if (baseline.format === 1) {
    validateCore(baseline)
    return baseline
  }
  validate(baseline)
  return baseline
}
export function differences(first, second) {
  if (first?.format === 1) validateCore(first)
  else validate(first)
  validate(second)
  const diffs = []
  if (first.format !== second.format) diffs.push('format')
  const fields = new Set([...Object.keys(first.conditions), ...Object.keys(second.conditions)])
  for (const k of fields) {
    if (!isDeepStrictEqual(first.conditions[k], second.conditions[k])) diffs.push(k)
  }
  for (const k of workloads) {
    if (first.runs[k].units !== second.runs[k].units) diffs.push(k)
  }
  return diffs
}
