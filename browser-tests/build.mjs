import { build } from 'esbuild'

// A browser bundle fails resolution on Node built-ins. Never inject polyfills.
await build({
  stdin: {
    contents: "import * as page from './dist/linked/main.js'; Object.assign(globalThis,page)",
    resolveDir: process.cwd(),
  },
  bundle: true,
  platform: 'browser',
  format: 'esm',
  outfile: 'dist/app.js',
})
