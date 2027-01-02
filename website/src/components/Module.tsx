import React, { useState } from 'react';
import Link from '@docusaurus/Link';
import useBaseUrl from '@docusaurus/useBaseUrl';
import { useDoc } from '@docusaurus/plugin-content-docs/client';
import CodeBlock from '@theme/CodeBlock';
import { groups } from '../../modules';
import styles from './Module.module.css';

type Groups = typeof groups;
type ModuleName = { [K in keyof Groups]: keyof Groups[K] }[keyof Groups];

function moduleName(input: string): ModuleName {
  const known = (name: string): name is ModuleName =>
    Object.values(groups).some(group => Object.hasOwn(group, name));
  if (!known(input)) throw new Error(`Unknown module: ${input}`);
  return input;
}

// The network of SignalR on Scala Native. The JVM has the same types in the module without `-net`.
const nativeOnly = (name: ModuleName) =>
  name === 'signalr-client-net' || name === 'signalr-server-net';

function targets(name: ModuleName) {
  const project = name.replace(/-([a-z])/g, (_, c: string) => c.toUpperCase());
  if (name === 'browser') return [['Scala.js', project]];
  if (nativeOnly(name)) return [['Native', project + 'Native']];
  if (name === 'lander' || name === 'tui-terminal' || name === 'tui-treesitter') return [['JVM', project]];
  return [['JVM', project + 'JVM'], ['Scala.js', project + 'JS'], ['Native', project + 'Native']];
}

// These modules add types to the package of another module.
const shared: Partial<Record<ModuleName, string>> = {
  'tui-terminal': 'tui',
  'signalr-client-net': 'signalr/client',
  'signalr-server-net': 'signalr/server',
  'logging-sinks': 'logging',
  'logging-config': 'logging',
  'eventing-mediator': 'eventing',
  'eventing-actors': 'eventing',
};

function Reference({ name }: { name: ModuleName }) {
  const base = useBaseUrl('/api/');
  const pkg = shared[name] ?? name.replaceAll('-', '/');
  const path = name === 'lander' ? 'moonrockz/lander' : `moonrockz/lander/${pkg}`;
  return (
    <span className={styles.links}>
      {targets(name).map(([label, project]) => (
        <a key={project} href={`${base}${project}/${path}.html`} aria-label={`${name} ${label} Scaladoc`}>
          {label}
        </a>
      ))}
    </span>
  );
}

export function Directory() {
  const [query, setQuery] = useState('');
  const term = query.trim().toLowerCase();
  const matches = Object.entries(groups).map(([title, modules]) => ({
    title,
    entries: Object.entries(modules).filter(([name, purpose]) =>
      `${title} ${name} ${purpose}`.toLowerCase().includes(term)),
  })).filter(group => group.entries.length > 0);

  return (
    <>
      <label className={styles.filter}>
        Filter modules
        <input type="search" value={query} placeholder="Try SignalR or logging"
          onChange={event => setQuery(event.target.value)} />
      </label>
      {matches.length === 0 && <p role="status">No modules match. Try a shorter search.</p>}
      {matches.map(({ title, entries }) => (
        <section key={title}>
          <h2>{title}</h2>
          <table>
            <thead><tr><th>Module guide</th><th>Use it to</th><th>Scaladoc</th></tr></thead>
            <tbody>
              {entries.map(([name, purpose]) => (
                <tr key={name}>
                  <td><Link to={`/docs/modules/${name}`}>{name}</Link></td>
                  <td>{purpose}</td>
                  <td><Reference name={moduleName(name)} /></td>
                </tr>
              ))}
            </tbody>
          </table>
        </section>
      ))}
    </>
  );
}

export default function Module() {
  const { metadata } = useDoc();
  const name = moduleName(metadata.id.replace(/^modules\//, ''));
  const artifact = name === 'lander' ? 'moon-lander' : 'moon-lander-' + name;
  const scope = name.endsWith('testkit') || name.endsWith('-tck') ? ' % Test' : '';
  const operator = name === 'browser' || nativeOnly(name) ? '%%%' : '%%';
  return (
    <>
      <p><strong>Scaladoc</strong> · <Reference name={name} /></p>
      <CodeBlock language="scala" title="build.sbt">
        {`libraryDependencies += "io.github.moonrockz" ${operator} "${artifact}" % landerVersion${scope}`}
      </CodeBlock>
      <p>
        Choose a <Link to="/docs/modules#version">landerVersion</Link>
        {targets(name).length > 1 && <> and use <code>%%%</code> for Scala.js or Native</>}.
      </p>
    </>
  );
}
