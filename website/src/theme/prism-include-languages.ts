import includeLanguages from '@theme-original/prism-include-languages';
import type { PrismLib } from 'prism-react-renderer';
import { extendScala } from '../prism/scala.mjs';

export default function prismIncludeLanguages(prism: PrismLib): void {
  includeLanguages(prism);
  extendScala(prism);
}
