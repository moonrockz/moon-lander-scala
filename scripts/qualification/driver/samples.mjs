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
export function summary(samples, field = 'ms') {
  const per = samples.map((s) => s[field] / s.operations).sort((a, b) => a - b)
  const mid = Math.floor(per.length / 2)
  return {
    median: per.length % 2 ? per[mid] : (per[mid - 1] + per[mid]) / 2,
    p95: per[Math.ceil(0.95 * per.length) - 1],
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
export function parseBaseline(text) {
  const baseline = JSON.parse(text)
  validate(baseline)
  return baseline
}
export function validate(report) {
  assert.ok(report && typeof report === 'object', 'expected a measurement report')
  assert.equal(report.format, 1)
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
    assert.ok(report.conditions[field]?.trim(), field)
  }
  assert.match(report.conditions.workloadSha256, /^[a-f0-9]{64}$/)
  for (const n of [report.size.raw, report.size.gzip]) assert.ok(Number.isSafeInteger(n) && n > 0)
  assert.deepEqual(Object.keys(report.runs).sort(), [...workloads].sort())
  for (const name of workloads) {
    const { units, samples, msPerOperation, admissionPerOperation } = report.runs[name]
    assert.equal(samples.length, 30)
    for (const sample of samples) check(name, units, sample)
    assert.deepEqual(msPerOperation, summary(samples))
    if (name === 'bounded') assert.deepEqual(admissionPerOperation, summary(samples, 'admission'))
  }
}
export function differences(first, second) {
  validate(first)
  validate(second)
  const fields = new Set([...Object.keys(first.conditions), ...Object.keys(second.conditions)])
  return [
    ...Array.from(fields).filter(
      (k) => !isDeepStrictEqual(first.conditions[k], second.conditions[k]),
    ),
    ...workloads.filter((k) => first.runs[k].units !== second.runs[k].units),
  ]
}
