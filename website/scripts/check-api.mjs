// Docusaurus checks its own routes. Scaladoc pages are plain static files.
import assert from 'node:assert/strict';
import { readFileSync, readdirSync, statSync } from 'node:fs';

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
  const search = readFileSync(`build/api/${project}/scripts/searchData.js`, 'utf8');
  assert(search.includes(path.join('/')), `Missing package in ${project} search index`);
}
console.log(`Checked ${guides.length} module guides and ${projects.length} Scaladoc references.`);
