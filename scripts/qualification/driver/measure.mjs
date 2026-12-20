import { chromium } from '@playwright/test'
import { createHash } from 'node:crypto'
import { createRequire } from 'node:module'
import { readFileSync, writeFileSync } from 'node:fs'
import { cpus, arch, platform, release } from 'node:os'
import { attribute, bundle, measureStartup, withPage } from './page.mjs'
import {
  workloads,
  attempts,
  calibrate,
  check,
  checkStartup,
  summary,
  startupSummary,
  validate,
  differences,
  parseBaseline,
} from './samples.mjs'

const require = createRequire(import.meta.url)
const [, , revision, java, previous] = process.argv
const baseline = previous === undefined ? undefined : parseBaseline(readFileSync(previous, 'utf8'))
const { size, code: prodCode, warnings } = await bundle('linked/main.js', ['runAcme'])
const attribution = await attribute('attribution/main.js', ['runAcme'])
const { code } = await bundle('benchmark/main.js', ['runAcme', 'discover', 'logging'])
const workloadHash = createHash('sha256')
for (const file of [
  'src/main/scala/Acme.scala',
  'src/main/scala/Bench.scala',
  'page.mjs',
  'samples.mjs',
  'measure.mjs',
])
  workloadHash.update(readFileSync(file))
const version = (file, pattern) => readFileSync(file, 'utf8').match(pattern)[1]
const startupSamples = await measureStartup(chromium, prodCode, 10, 2)
for (const sample of startupSamples) checkStartup(sample)
const startup = {
  trials: startupSamples.length,
  samples: startupSamples,
  loadMs: startupSummary(startupSamples, 'loadMs'),
  firstRunMs: startupSummary(startupSamples, 'firstRunMs'),
  totalMs: startupSummary(startupSamples, 'totalMs'),
}
console.log('startup', startup.trials, {
  loadMs: startup.loadMs,
  firstRunMs: startup.firstRunMs,
  totalMs: startup.totalMs,
})
const report = await withPage(chromium, code, async (page, url, _, engine) => {
  await page.goto(url)
  const conditions = {
    os: [platform(), release(), arch()].join(' '),
    cpu: cpus()[0].model,
    engine: 'Chromium ' + engine,
    node: process.version,
    java,
    scala: version('build.sbt', /scalaVersion := "([^"]+)"/),
    scalaJS: version('project/plugins.sbt', /"sbt-scalajs" % "([^"]+)"/),
    sbt: version('project/build.properties', /sbt[.]version=(.+)/),
    toml: require('./package-lock.json').packages['node_modules/smol-toml'].version,
    workloadSha256: workloadHash.digest('hex'),
    playwright: require('@playwright/test/package.json').version,
    esbuild: require('esbuild/package.json').version,
    mode: 'fullLinkJS ESM, esbuild browser minify, gzip 9, headless',
    workload:
      'v2: cold startup (10 fresh contexts, prod bundle, /private/acme.toml); SmallestModules attribution; selected File server.port=8080, 50 loads; 1000 Loaded {Count} settings, Count=1, counting console, 512 bytes/event, drain before close',
  }
  const quantum = await page.evaluate(() => {
    const file = new File(['server.port=8080'], 'acme.toml')
    window.trial = async (name, n) => {
      if (name.startsWith('depth')) return window.api.discover(Number(name.slice(5)), n, file)
      const originals = { info: console.info, debug: console.debug }
      let delivered = 0,
        invalid = 0
      console.debug = () => {
        invalid++
      }
      console.info = (message, fields) => {
        if (fields?.Count !== 1 || !message.endsWith(' [INF] Loaded 1 settings')) invalid++
        delivered++
      }
      try {
        const result = await window.api.logging(name, n)
        if (invalid) throw new Error('wrong console payload')
        return { ...result, delivered }
      } finally {
        Object.assign(console, originals)
      }
    }
    let last = performance.now(),
      tick = Infinity,
      count = 0
    for (let i = 0; i < 1000000 && count < 32; i++) {
      const time = performance.now()
      if (time > last) {
        tick = Math.min(tick, time - last)
        count++
        last = time
      }
    }
    if (!Number.isFinite(tick)) throw new Error('timer did not advance')
    return tick
  })
  const runs = {}
  const frozenBaseline = baseline?.format === 2 ? baseline : undefined
  for (const name of workloads) {
    const run = (units) =>
      page.evaluate(([id, n]) => window.trial(id, n), [name, attempts(name, units)])
    const units = await calibrate(name, quantum, run, frozenBaseline?.runs[name].units)
    const samples = []
    for (let i = 0; i < 30; i++) {
      const sample = await run(units)
      check(name, units, sample)
      samples.push(sample)
    }
    runs[name] = { units, samples, msPerOperation: summary(samples) }
    if (name === 'bounded') runs[name].admissionPerOperation = summary(samples, 'admission')
    console.log(name, units, runs[name].msPerOperation)
  }
  return {
    format: 2,
    revision,
    conditions,
    quantum,
    size: { ...size, warnings, attribution },
    startup,
    runs,
  }
})
validate(report)
const mismatches = baseline ? differences(baseline, report) : []
writeFileSync('measurement.json', JSON.stringify(report) + '\n')
if (mismatches.length) writeFileSync('incompatible.txt', mismatches.join(', '))
