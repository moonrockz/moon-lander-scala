// CI policy and GitHub Actions adapter. No package installation is needed on the scope runner.
import {execFileSync} from 'node:child_process';
import {createHash} from 'node:crypto';
import {appendFileSync, readFileSync} from 'node:fs';
import {pathToFileURL} from 'node:url';

export const slices = ['linux', 'windows', 'macos', 'js', 'native', 'tck'];

export function select(event, labels, input = '') {
  const requested = new Set(['linux']);
  const manual = event === 'workflow_dispatch';
  const tokens = manual && input.trim() ? input.split(',').map(s => s.trim())
    : event === 'pull_request' ? labels.filter(s => s.startsWith('ci:')).map(s => s.slice(3)) : [];
  for (const token of tokens) {
    if (token === 'full') slices.forEach(s => requested.add(s));
    else if (slices.includes(token)) requested.add(token);
    else if (manual) throw new Error('Unknown CI slice. Choose ' + [...slices, 'full'].join(', '));
  }
  return slices.filter(s => requested.has(s));
}

function liveLabels(repo, number) {
  // Re-runs retain the original event payload. Never silently drop an opt-in on an API error.
  const json = execFileSync('gh', ['api', 'repos/' + repo + '/pulls/' + number], {encoding: 'utf8'});
  return JSON.parse(json).labels.map(label => label.name);
}

const git = (...args) => execFileSync('git', args, {maxBuffer: 64 * 1024 * 1024});
const sha = /^[0-9a-f]{40}$/;

function requirement(path) {
  return path.startsWith('openspec/changes/') || path.startsWith('openspec/specs/')
    || path === 'openspec/ears.yaml';
}

// Hash exact Git entries (mode, type, object ID and raw path), independent of checkout mtimes.
function codeHash() {
  const tree = git('ls-tree', '-rz', '--full-tree', 'HEAD');
  const hash = createHash('sha256');
  for (let start = 0; start < tree.length;) {
    const end = tree.indexOf(0, start);
    const tab = tree.indexOf(9, start);
    if (tab < start || tab >= end) throw new Error('Invalid Git tree entry');
    if (!requirement(tree.toString('utf8', tab + 1, end))) hash.update(tree.subarray(start, end + 1));
    start = end + 1;
  }
  return hash.digest('hex');
}

export function scope(event, payload, repo, input, getLabels = liveLabels) {
  const pr = event === 'pull_request' ? payload.pull_request : undefined;
  const number = payload.number;
  if (event === 'pull_request' && (!pr || !Number.isSafeInteger(number) || number <= 0)) {
    throw new Error('Missing pull request metadata');
  }
  const selected = select(event, pr ? getLabels(repo, number) : [], input);
  const run = {selected, suffix: ''};
  if (!pr && event !== 'push') return run;
  const base = pr ? pr.base.sha : payload.before;
  if (!sha.test(base) || /^0+$/.test(base)) return run;
  try {
    // The first parent is the PR base. The previous PR head can hide earlier code changes.
    if (pr && (git('rev-parse', 'HEAD^1').toString().trim() !== base ||
               git('rev-parse', 'HEAD^2').toString().trim() !== pr.head.sha)) return run;
    const paths = git('diff', '--no-renames', '--name-only', '-z', base, 'HEAD', '--')
      .toString().split('\0').filter(Boolean);
    if (!paths.length) return run;
    if (paths.every(requirement)) return {selected: [], suffix: ''};
    if (pr && repo && pr.head.repo?.full_name === repo) {
      return {selected, suffix: number + '-' + codeHash()};
    }
  } catch {
    console.warn('Cannot prove the diff or code hash. Running all selected slices without reuse.');
  }
  return run;
}

export function plan({selected, suffix}, hits) {
  return Object.fromEntries(slices.map(s => [s, !selected.includes(s) ? 'skip'
    : suffix && hits[s] === 'true' ? 'cached' : 'run']));
}

export function evaluate(needs) {
  const failures = [];
  const passed = [];
  for (const job of ['scope', 'lint', 'docs']) {
    if (needs[job]?.result !== 'success') failures.push(job + ' must succeed');
  }
  const outputs = needs.scope?.outputs;
  const states = JSON.parse(outputs?.plan || '{}');
  for (const s of slices) {
    const result = needs[s]?.result;
    const state = states[s];
    if (state === 'run' && result === 'success') {
      if (needs.scope.result === 'success' && outputs.suffix) passed.push(s);
    } else if (!((state === 'skip' || (state === 'cached' && outputs?.suffix)) && result === 'skipped')) {
      failures.push(s + ': ' + result + ' (scope: ' + state + ')');
    }
  }
  return {failures, passed};
}

function main(command, env) {
  function output(name, value) {
    const line = name + '=' + (typeof value === 'string' ? value : JSON.stringify(value));
    console.log(line);
    appendFileSync(env.GITHUB_OUTPUT, line + '\n');
  }
  if (command === 'select') {
    const payload = JSON.parse(readFileSync(env.GITHUB_EVENT_PATH, 'utf8'));
    const {selected, suffix} = scope(env.GITHUB_EVENT_NAME, payload, env.GITHUB_REPOSITORY, env.CI_SLICES);
    output('selected', selected);
    output('suffix', suffix);
  } else if (command === 'plan') {
    const steps = JSON.parse(env.STEPS);
    const {selected, suffix} = steps.select.outputs;
    const hits = Object.fromEntries(slices.map(s => [s, steps[s]?.outputs?.['cache-hit']]));
    output('plan', plan({selected: JSON.parse(selected), suffix}, hits));
  } else if (command === 'evaluate') {
    const {failures, passed} = evaluate(JSON.parse(env.NEEDS));
    for (const failure of failures) console.error('::error::' + failure);
    // The gate fails only after successful siblings have saved their markers.
    output('passed', passed);
    output('ok', String(failures.length === 0));
  } else throw new Error('Expected select, plan or evaluate');
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  main(process.argv[2], process.env);
}
