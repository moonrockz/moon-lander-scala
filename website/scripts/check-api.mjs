// Docusaurus checks its own routes. Scaladoc pages are plain static files.
import assert from 'node:assert/strict';
import { readFileSync, readdirSync, statSync } from 'node:fs';
import { runInNewContext } from 'node:vm';

// Exercise the generated click listener without loading any CDN scripts. A package and its
// API index are separate documents. The browser needs the default action to reach the index.
function checkNavigation(script, link, project) {
  const location = new URL(link, 'https://example.org/moon-lander-scala/api/');
  const href = new URL(`/moon-lander-scala/api/${project}/index.html`, location).href;
  const button = { addEventListener() {} };
  const anchor = {
    href,
    addEventListener(name, callback) {
      if (name === 'click') this.click = callback;
    },
  };
  const document = {
    body: button,
    getElementById: () => button,
    getElementsByClassName: () => [],
    querySelectorAll: selector => selector === 'a' ? [anchor] : [],
    querySelector: () => null,
  };
  runInNewContext(`${script}\nattachAllListeners();`, {
    URL, document, location,
    window: { location, addEventListener() {} },
    sessionStorage: { getItem: () => null },
    IntersectionObserver: class {},
  });
  let stopped = false;
  anchor.click({
    button: 0,
    stopPropagation() { stopped = true; },
    preventDefault() { assert.fail(`${project} blocked navigation to ${href} without a loader`); },
  });
  assert(stopped, `${project} forwarded the link click to the sidebar row a second time`);
}

const directory = 'build/docs/modules';
function references(page) {
  const html = readFileSync(`${page}/index.html`, 'utf8');
  const links = [...html.matchAll(/href="\/moon-lander-scala\/api\/([^"]+)"/g)].map(m => m[1]);
  assert(links.length, `${page} has no Scaladoc links`);
  return links;
}

const guides = readdirSync(directory, { withFileTypes: true }).filter(item => item.isDirectory());
const links = references(directory);
const guideLinks = guides.flatMap(guide => references(`${directory}/${guide.name}`));
assert.deepEqual(guideLinks.sort(), links.sort(), 'Module guides and the directory must cover the same APIs');

const projects = links.map(link => link.split('/')[0]);
assert.deepEqual(projects.sort(), readdirSync('build/api').sort(), 'Each published target needs one guide');
for (const link of links) {
  const [project, ...path] = link.split('/');
  assert(statSync(`build/api/${link}`).size, `Empty package page for ${project}`);
  const script = readFileSync(`build/api/${project}/scripts/ux.js`, 'utf8');
  checkNavigation(script, link, project);
  const search = readFileSync(`build/api/${project}/scripts/searchData.js`, 'utf8');
  assert(search.includes(path.join('/')), `Missing package in ${project} search index`);
}
console.log(`Checked ${guides.length} module guides and ${projects.length} Scaladoc references.`);
