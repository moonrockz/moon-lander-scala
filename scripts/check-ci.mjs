// Exercise the CI adapter without a GitHub token, network access or a checkout of a real PR.
import assert from 'node:assert/strict';
import {execFileSync} from 'node:child_process';
import {mkdtempSync, mkdirSync, readFileSync, rmSync, writeFileSync} from 'node:fs';
import {tmpdir} from 'node:os';
import {join} from 'node:path';
import {evaluate, plan, scope, select, slices} from './ci-scope.mjs';

assert.deepEqual(select('pull_request', ['bug', 'ci:unknown']), ['linux']);
assert.deepEqual(select('pull_request', ['ci:native', 'ci:windows', 'ci:windows']), ['linux', 'windows', 'native']);
assert.deepEqual(select('pull_request', ['ci:full']), slices);
assert.deepEqual(select('workflow_dispatch', [], ' js, macos, tck '), ['linux', 'macos', 'js', 'tck']);
assert.deepEqual(select('workflow_dispatch', [], 'full'), slices);
assert.throws(() => select('workflow_dispatch', [], 'full,typo'), /Unknown/);
for (const event of ['merge_group', 'push']) {
  assert.deepEqual(scope(event, {}, 'org/repo', 'full'), {selected: ['linux'], suffix: ''});
}

// A Git hook can export the real checkout's index and repository to its children.
// These fixtures and the scope adapter must see only their disposable repository.
for (const key of Object.keys(process.env)) {
  if (key.startsWith('GIT_')) delete process.env[key];
}
process.env.GIT_CONFIG_NOSYSTEM = '1';
process.env.GIT_CONFIG_GLOBAL = process.platform === 'win32' ? 'NUL' : '/dev/null';
const root = process.cwd();
const dir = mkdtempSync(join(tmpdir(), 'ci-scope-'));
try {
  process.chdir(dir);
  const git = (...args) => execFileSync('git', args, {encoding: 'utf8'}).trim();
  git('init', '-q', '-b', 'main');
  git('config', 'user.email', 'fixture@example.invalid');
  git('config', 'user.name', 'Fixture');
  git('config', 'commit.gpgSign', 'false');
  const commit = (...parents) => git('commit-tree', git('write-tree'), '-m', 'fixture',
    ...parents.flatMap(p => ['-p', p]));
  writeFileSync('core.scala', 'base');
  git('add', 'core.scala');
  const base = commit();
  const repo = 'org/repo';
  const payload = {number: 7, pull_request: {
    base: {sha: base}, head: {repo: {full_name: repo}}, labels: [{name: 'ci:macos'}]
  }};
  const merge = () => {
    git('add', '-A');
    const head = commit(base);
    payload.pull_request.head.sha = head;
    git('update-ref', 'HEAD', commit(base, head));
  };
  let labels = [];
  const pr = () => scope('pull_request', payload, repo, '', (name, number) => {
    assert.equal(name, repo);
    assert.equal(number, 7);
    return labels;
  });
  mkdirSync('openspec/specs/core', {recursive: true});
  writeFileSync('openspec/specs/core/spec.md', 'a rule');
  merge();
  assert.deepEqual(pr(), {selected: [], suffix: ''});
  assert.deepEqual(scope('push', {before: base}).selected, []);
  assert.deepEqual(scope('merge_group', payload).selected, ['linux']);
  // A rename out of the code tree includes a deletion even if the blob is unchanged.
  git('mv', 'core.scala', 'openspec/specs/core/old.md');
  merge();
  assert.deepEqual(pr().selected, ['linux']);
  git('mv', 'openspec/specs/core/old.md', 'core.scala');
  writeFileSync('core.scala', 'changed');
  merge();
  const first = pr();
  assert.deepEqual(first.selected, ['linux']); // The event's old macOS label was removed.
  assert.match(first.suffix, /^7-[0-9a-f]{64}$/);
  labels = ['ci:js'];
  assert.deepEqual(pr().selected, ['linux', 'js']);
  assert.throws(() => scope('pull_request', payload, repo, '', () => { throw Error('API down'); }), /API down/);
  payload.before = payload.pull_request.head.sha;
  writeFileSync('openspec/specs/core/spec.md', 'revised');
  merge();
  assert.equal(pr().suffix, first.suffix); // Earlier code still counts, but a spec edit preserves its key.
  writeFileSync('openspec/port.yaml', 'new upstream');
  merge();
  assert.notEqual(pr().suffix, first.suffix);
  const second = pr();
  writeFileSync('core.scala', 'changed again');
  merge();
  assert.notEqual(pr().suffix, second.suffix);
  payload.pull_request.head.repo.full_name = 'fork/repo';
  assert.deepEqual(pr(), {selected: ['linux', 'js'], suffix: ''});
  payload.pull_request.head.repo.full_name = repo;
  payload.pull_request.base.sha = payload.before;
  assert.deepEqual(pr(), {selected: ['linux', 'js'], suffix: ''});
} finally {
  process.chdir(root);
  rmSync(dir, {recursive: true, force: true});
}

// Exercise the actual output handoff with a cache hit, a miss and skipped lookups.
const scratch = mkdtempSync(join(tmpdir(), 'ci-outputs-'));
try {
  const outputFile = join(scratch, 'output');
  function invoke(command, env) {
    writeFileSync(outputFile, '');
    execFileSync(process.execPath, ['scripts/ci-scope.mjs', command], {
      env: {...process.env, GITHUB_OUTPUT: outputFile, ...env}
    });
    return Object.fromEntries(readFileSync(outputFile, 'utf8').trim().split('\n').map(line => line.split('=')));
  }
  const event = join(scratch, 'event');
  writeFileSync(event, '{}');
  const dispatch = invoke('select', {
    GITHUB_EVENT_PATH: event, GITHUB_EVENT_NAME: 'workflow_dispatch', CI_SLICES: 'js'
  });
  assert.deepEqual(JSON.parse(dispatch.selected), ['linux', 'js']);
  assert.equal(dispatch.suffix, '');
  const steps = {
    select: {outputs: {...dispatch, suffix: '7-' + 'a'.repeat(64)}},
    linux: {outputs: {'cache-hit': 'true'}}, js: {outputs: {}}, tck: {outcome: 'skipped'}
  };
  const resolved = invoke('plan', {STEPS: JSON.stringify(steps)});
  const actual = JSON.parse(resolved.plan);
  assert.equal(actual.linux, 'cached');
  assert.equal(actual.js, 'run');
  assert.equal(actual.tck, 'skip');
} finally {
  rmSync(scratch, {recursive: true, force: true});
}

const suffix = '7-' + 'a'.repeat(64);
const selected = ['linux', 'macos', 'native'];
const states = plan({selected, suffix}, {linux: 'true', macos: 'false', windows: 'true'});
assert.deepEqual(states, {linux: 'cached', windows: 'skip', macos: 'run', js: 'skip', native: 'run', tck: 'skip'});
assert.equal(plan({selected, suffix: ''}, {linux: 'true'}).linux, 'run');
const needs = {
  scope: {result: 'success', outputs: {plan: JSON.stringify(states), suffix}},
  lint: {result: 'success'}, docs: {result: 'success'},
  ...Object.fromEntries(slices.map(s => [s, {result: states[s] === 'run' ? 'success' : 'skipped'}]))
};
assert.deepEqual(evaluate(needs), {failures: [], passed: ['macos', 'native']});
for (const result of ['cancelled', 'skipped', 'failure', undefined]) {
  const verdict = evaluate({...needs, macos: {result}});
  assert.equal(verdict.failures.length, 1);
  assert.deepEqual(verdict.passed, ['native']);
}
for (const job of ['scope', 'lint', 'docs']) {
  assert.ok(evaluate({...needs, [job]: {result: 'skipped'}}).failures.length);
}
assert.ok(evaluate({...needs, scope: {result: 'success', outputs: {}}}).failures.length);

// Catch wiring drift between the static jobs, cache steps and the policy.
const workflow = readFileSync('.github/workflows/ci.yml', 'utf8');
const action = readFileSync('.github/actions/scope/action.yml', 'utf8');
for (const s of slices) {
  assert.ok(action.includes('key: ci-' + s + '-passed-v2-'));
  assert.ok(workflow.includes('key: ci-' + s + '-passed-v2-'));
  assert.ok(workflow.includes(")." + s + " == 'run'"));
}
assert.ok(workflow.includes('needs: [scope, lint, docs, ' + slices.join(', ') + ']'));
console.log('CI scope, Git comparisons, pass reuse and aggregate checks passed.');
