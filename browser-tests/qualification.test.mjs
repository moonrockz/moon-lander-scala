import assert from 'node:assert/strict'
import {cases,complete} from './qualification.mjs'
const engines = ['chromium','firefox','webkit']
const results = engines.flatMap(engine => cases.map(id => ({engine,id,status:'passed'})))
assert(complete(engines,results))
assert(!complete(engines,[]))
assert(!complete(engines,results.filter(row => row.engine !== 'webkit')))
assert(!complete(engines,results.slice(1)))
for (const status of ['skipped','failed']) {
  assert(!complete(engines,[...results.slice(0,-1),{...results.at(-1),status}]))
}
