import { cp } from 'node:fs/promises';
import path from 'node:path';
import type { LoadContext, Plugin } from '@docusaurus/types';
import type {} from 'webpack-dev-server';

/**
 * Serves the Scaladoc that `sbt apiDocs` staged at `/api/`. It is no static directory of
 * Docusaurus, because that opens and watches each of its many thousand files at the same time.
 */
export function scaladoc({ siteDir, baseUrl }: LoadContext): Plugin {
  const reference = path.join(siteDir, 'target/reference');
  return {
    name: 'scaladoc',
    configureWebpack: () => ({
      devServer: { static: [{ directory: reference, publicPath: baseUrl, watch: false }] },
    }),
    postBuild: ({ outDir }) => cp(reference, outDir, { recursive: true }),
  };
}
