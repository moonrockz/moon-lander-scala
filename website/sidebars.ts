import type { SidebarsConfig } from '@docusaurus/plugin-content-docs';

const sidebars: SidebarsConfig = {
  docsSidebar: [
    'intro',
    {
      type: 'category',
      label: 'Architecture',
      items: [
        'architecture/principles',
        'architecture/testing-and-tcks',
      ],
    },
    {
      type: 'category',
      label: 'User Journeys',
      items: [
        'journeys/roadmap',
        'journeys/hello',
        'journeys/check',
        {
          type: 'category',
          label: 'Terminal UI',
          items: [
            'journeys/terminal-progress',
            'journeys/terminal-apps',
            'journeys/terminal-workspaces',
            'journeys/terminal-grids',
            'journeys/terminal-menus',
            'journeys/terminal-skins',
            'journeys/terminal-themes',
            'journeys/terminal-trees',
          ],
        },
        'journeys/observe',
        'journeys/worker',
        'journeys/parent',
        'journeys/browser',
        'journeys/qualification',
        'journeys/time-limits',
        'journeys/log-events',
        'journeys/log-settings',
        'journeys/named-properties',
        'journeys/rolling-plan',
        'journeys/file-writer',
        'journeys/mediator',
        'journeys/actors',
        'journeys/actor-work',
        'journeys/eventing',
        'journeys/messaging-parity',
        'journeys/mediator-parity',
        'journeys/mediator-composition',
        'journeys/available-workers',
        'journeys/coordination',
        'journeys/runtime-events',
        'journeys/actor-scheduling',
        'journeys/receive-programs',
        'journeys/signalr',
        'journeys/signalr-network',
        'journeys/signalr-compatibility',
        'journeys/authorization',
        'journeys/openrpc',
        'journeys/notebooks',
      ],
    },
  ],
};

export default sidebars;
