import assert from 'node:assert/strict';
import test from 'node:test';
import { createElement } from 'react';
import { renderToStaticMarkup } from 'react-dom/server';
import { Highlight, Prism, themes } from 'prism-react-renderer';
import { extendScala, withScala } from '../src/prism/scala.mjs';

// Load the same languages on the renderer's Prism instance as Docusaurus.
globalThis.Prism = Prism;
await import('prismjs/components/prism-java.js');
await import('prismjs/components/prism-scala.js');
delete globalThis.Prism;
extendScala(Prism);

function render(code, theme, language = 'scala') {
  let lines;
  renderToStaticMarkup(createElement(Highlight, { code, theme, language }, ({ tokens, getTokenProps }) => {
    lines = tokens.map(line => line.map(token => ({
      text: token.content,
      role: token.types.at(-1),
      color: getTokenProps({ token }).style?.color,
    })));
    return null;
  }));
  assert.equal(lines.map(line => line.map(t => t.text).join('')).join('\n'), code);
  return lines.flat();
}

const example = [
  'import project.api.{View as Block}',
  'enum Msg:',
  '  case Load(key: String)',
  'def read[A](id: A)(using Fetch[A]): A < (Async & Abort[Error]) =',
  '  for item <- Store.open[A](id) yield item',
  'val label = s"Ready: ${user.name} $count"',
  'val delay = 5.seconds',
  'val result = items.map(n => n + 1)',
  'if ready then show(label) else false',
  'ready match { case true => show(label); case _ => () }',
  'val end = menu.open',
  'opaque type UserId = String',
  'given defaultKey: UserId = makeKey("id")',
  '// val ignore = Fake.run(42)',
  'val literal = "def example: String"',
].join('\n');

function luminance(hex) {
  assert.match(hex, /^#[\da-f]{6}$/i);
  const [r, g, b] = hex.slice(1).match(/../g).map(pair => parseInt(pair, 16) / 255)
    .map(x => x <= 0.04045 ? x / 12.92 : ((x + 0.055) / 1.055) ** 2.4);
  return 0.2126 * r + 0.7152 * g + 0.0722 * b;
}

for (const [mode, base] of [['light', themes.github], ['dark', themes.dracula]]) {
  const theme = withScala(base, mode);
  test(`Scala roles survive rendering in ${mode} mode`, () => {
    const tokens = render(example, theme);
    const roles = {
      'project.api': 'namespace', as: 'scala-keyword', enum: 'keyword', Msg: 'class-name',
      case: 'control-flow', key: 'parameter', read: 'method-name', using: 'keyword',
      Async: 'class-name', '<': 'operator', item: 'generator', '<-': 'arrow',
      open: 'member-call', show: 'function', label: 'binding', name: 'property', count: 'expression',
      '5': 'number', seconds: 'property', n: 'lambda-parameter', then: 'control-flow',
      end: 'binding', opaque: 'keyword', given: 'keyword', defaultKey: 'binding',
      true: 'boolean', false: 'boolean', '// val ignore = Fake.run(42)': 'comment',
      '"def example: String"': 'string',
    };
    for (const [text, role] of Object.entries(roles)) {
      assert.ok(tokens.some(t => t.text === text && t.role === role), `${text} should be ${role}`);
    }
    assert.ok(tokens.some(t => t.text === 'open' && t.role === 'property'));
    const distinct = ['def', 'read', 'key', 'Async', 'label', 'case', '5', '"def example: String"'];
    const colors = distinct.map(text => tokens.find(t => t.text === text)?.color);
    assert.ok(colors.every(Boolean));
    assert.equal(new Set(colors).size, distinct.length);
    const java = 'class Example { int value = 1; }';
    assert.deepEqual(render(java, theme, 'java'), render(java, base, 'java'));
  });

  test(`Scala colors contrast with the ${mode} code background`, () => {
    const bg = luminance(theme.plain.backgroundColor);
    for (const { types, style } of theme.styles.filter(s => s.languages?.includes('scala'))) {
      const fg = luminance(style.color);
      const ratio = (Math.max(bg, fg) + 0.05) / (Math.min(bg, fg) + 0.05);
      assert.ok(ratio >= 4.5, `${types} contrast is ${ratio}`);
    }
  });
}
