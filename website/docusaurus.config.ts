import { themes as prismThemes } from 'prism-react-renderer';
import type { Config } from '@docusaurus/types';
import type * as Preset from '@docusaurus/preset-classic';
import { withScala } from './src/prism/scala.mjs';
import { scaladoc } from './scaladoc';

const config: Config = {
  title: 'Moon-Lander for Scala',
  tagline: 'Application framework for Scala 3 & Kyo — ADTs, immutability, explicit effects, and reusable TCKs.',
  favicon: 'img/favicon.ico',

  url: 'https://moonrockz.github.io',
  baseUrl: '/moon-lander-scala/',

  organizationName: 'moonrockz',
  projectName: 'moon-lander-scala',

  plugins: [scaladoc],
  onBrokenLinks: 'throw',
  onBrokenMarkdownLinks: 'throw',

  i18n: {
    defaultLocale: 'en',
    locales: ['en'],
  },

  markdown: {
    mermaid: true,
  },

  themes: ['@docusaurus/theme-mermaid'],

  presets: [
    [
      'classic',
      {
        docs: {
          sidebarPath: './sidebars.ts',
          editUrl: 'https://github.com/moonrockz/moon-lander-scala/tree/main/website/',
        },
        blog: false,
        theme: {
          customCss: './src/css/custom.css',
        },
      } satisfies Preset.Options,
    ],
  ],

  themeConfig: {
    image: 'img/moon-lander-scala-badge.png',
    colorMode: {
      defaultMode: 'dark',
      respectPrefersColorScheme: true,
    },
    navbar: {
      title: 'Moon-Lander Scala',
      logo: {
        alt: 'Moon-Lander Scala Mascot',
        src: 'img/logo-64.png',
      },
      items: [
        {
          type: 'docSidebar',
          sidebarId: 'docsSidebar',
          position: 'left',
          label: 'Docs',
        },
        {
          to: '/docs/modules',
          label: 'Modules & API',
          position: 'left',
        },
        {
          to: '/docs/journeys/roadmap',
          label: 'User Journeys',
          position: 'left',
        },
        {
          href: 'https://github.com/moonrockz/moon-lander-scala',
          label: 'GitHub',
          position: 'right',
        },
      ],
    },
    footer: {
      style: 'dark',
      links: [
        {
          title: 'Documentation',
          items: [
            { label: 'Getting Started', to: '/docs/intro' },
            { label: 'Modules & API', to: '/docs/modules' },
            { label: 'Design Principles', to: '/docs/architecture/principles' },
            { label: 'Testing & TCKs', to: '/docs/architecture/testing-and-tcks' },
            { label: 'User Journey Roadmap', to: '/docs/journeys/roadmap' },
          ],
        },
        {
          title: 'Moonrockz Ecosystem',
          items: [
            { label: 'Moon-Lander (MoonBit)', href: 'https://github.com/moonrockz/moon-lander' },
            { label: 'Eventing (Scala 3 + Kyo)', href: 'https://github.com/moonrockz/eventing-scala' },
            { label: 'Mission Control', href: 'https://github.com/moonrockz/mission-control' },
            { label: 'Moonbase', href: 'https://github.com/moonrockz/moonbase' },
          ],
        },
      ],
      copyright: `Copyright © ${new Date().getFullYear()} Moonrockz. Apache-2.0 License.`,
    },
    prism: {
      theme: withScala(prismThemes.github, 'light'),
      darkTheme: withScala(prismThemes.dracula, 'dark'),
      additionalLanguages: ['java', 'scala', 'bash', 'gherkin', 'toml', 'yaml'],
    },
  } satisfies Preset.ThemeConfig,
};

export default config;
