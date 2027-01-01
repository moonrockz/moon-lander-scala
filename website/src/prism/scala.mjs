// @ts-check

/** @param {import('prism-react-renderer').PrismLib} prism */
export function extendScala(prism) {
  const { languages } = prism;
  const scala = /** @type {Record<string, import('prismjs').GrammarValue>} */ (languages.scala);

  // Prism's Scala grammar inherits Java's angle-bracket generics and imports,
  // but drops class names and functions. Keep its strings and interpolation.
  delete scala.generics;
  delete scala.import;
  scala.annotation = /@[\w.]+/;
  scala.namespace = {
    pattern: /(\b(?:import|export|package)\s+)[a-z_]\w*(?:\.[a-z_]\w*)*/,
    lookbehind: true,
  };
  // Leave the dot in 5.seconds for the member selector.
  scala.number = /\b(?:0x[\da-f_]+|0b[01_]+|\d[\d_]*(?:\.[\d_]+)?(?:e[+-]?[\d_]+)?)[dfl]?\b/i;

  // Run after comments and strings, while declaration prefixes are still available.
  // insertBefore also updates the grammar inside interpolated expressions.
  languages.insertBefore('scala', 'keyword', {
    'method-name': { pattern: /(\bdef\s+)(?:\w+|`[^`\r\n]+`)/, lookbehind: true },
    binding: {
      pattern: /(\b(?:val|var)\s+|\bgiven\s+(?=\w+\s*:))\w+/,
      lookbehind: true,
    },
    generator: /\b[a-z_]\w*(?=[ \t]*<-)/,
    // Contextual keywords such as 'open' can also be ordinary members.
    'member-call': { pattern: /(\.)[a-z_]\w*(?=[ \t]*[({\[])/, lookbehind: true },
    property: { pattern: /(\.)[a-z_]\w*/, lookbehind: true },
    'lambda-parameter': [
      /\b(?!(?:true|false|null)\b)[a-z_]\w*(?=[ \t]*=>)/,
      {
        pattern: /\(\s*[a-z_]\w*(?:\s*,\s*[a-z_]\w*)*\s*\)(?=\s*=>)/,
        inside: { punctuation: /[(),]/ },
      },
    ],
    'control-flow': /\b(?:case|catch|do|else|finally|for|if|match|return|then|throw|try|while|yield)\b/,
    'scala-keyword': /\b(?:export|as)\b|\bend(?=\s+\w)/,
    arrow: /<-|=>/,
  });

  languages.insertBefore('scala', 'operator', {
    'class-name': /\b[A-Z]\w*\b/,
    function: /\b[a-z_]\w*(?=[ \t]*[({\[])/,
    parameter: /\b[a-z_]\w*(?=[ \t]*(?::(?!:)|=(?!=)))/,
  });
}

/**
 * Keep the site's existing themes for every other language.
 * @param {import('prism-react-renderer').PrismTheme} theme
 * @param {'light' | 'dark'} mode
 * @returns {import('prism-react-renderer').PrismTheme}
 */
export function withScala(theme, mode) {
  /** @type {[string[], string, string][]} */
  const colors = [
    // Token roles                                     Light      Dark
    [['keyword', 'scala-keyword'],                     '#7433ad', '#cbabff'],
    [['control-flow', 'arrow'],                        '#ac2357', '#ff91ad'],
    [['class-name', 'builtin'],                        '#006c69', '#62ded4'],
    [['method-name', 'member-call', 'function'],       '#1559b0', '#84bbff'],
    [['binding', 'generator', 'annotation'],           '#895300', '#ffda82'],
    [['parameter', 'lambda-parameter', 'expression'],  '#8e411c', '#ffbd8a'],
    [['property'],                                     '#0b6482', '#abd6ff'],
    [['number', 'boolean', 'symbol'],                  '#a43722', '#ff9973'],
    [['string', 'char'],                               '#306a22', '#ace58a'],
    [['operator', 'interpolation'],                    '#98406c', '#f3a7d2'],
    [['namespace', 'punctuation'],                     '#505e77', '#bac6df'],
    [['comment'],                                      '#596778', '#a2aec5'],
  ];
  /** @type {import('prism-react-renderer').PrismTheme['styles']} */
  const styles = colors.map(([types, light, dark]) => ({
    languages: ['scala'],
    types,
    style: {
      color: mode === 'dark' ? dark : light,
      // Reset the base themes' italic keywords and translucent namespaces.
      ...(types.includes('keyword') && { fontStyle: 'normal' }),
      ...(types.includes('namespace') && { opacity: 1 }),
    },
  }));
  return {
    plain: theme.plain,
    styles: [...theme.styles, ...styles],
  };
}
