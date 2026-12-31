// The sidebar, API directory and individual guides share the same module names.
export const groups = {
  'Application foundations': {
    core: 'Validate names, paths and time limits',
    config: 'Resolve layered settings and track their sources',
    diagnostics: 'Collect, suppress and export structured findings',
    logging: 'Filter events and deliver them to destinations',
    hosting: 'Run commands and supervise services',
    lander: 'Launch the JVM example applications',
    browser: 'Load browser files and bridge JavaScript promises',
  },
  'Messaging and access': {
    mediator: 'Dispatch requests and publish notifications',
    actors: 'Give mutable work a single mailbox owner',
    eventing: 'Connect decisions, stored events and projections',
    auth: 'Make access decisions from verified claims',
  },
  'Real-time applications': {
    signalr: 'Describe methods and encode protocol messages',
    hubs: 'Bind handlers and route calls to clients',
    'signalr-server': 'Expose a hub over HTTP and WebSockets',
    'signalr-client': 'Connect to a hub and invoke a method',
  },
  'Documents and terminals': {
    openrpc: 'Read, edit and validate API descriptions',
    notebooks: 'Convert DIB and Jupyter notebooks',
    tui: 'Build and test interactive views in memory',
    'tui-terminal': 'Run a terminal app or print a report',
  },
  'Testing and contracts': {
    testkit: 'Check typed results and coordinate asynchronous tests',
    'signalr-testkit': 'Construct protocol fixtures',
    'config-tck': 'Check configuration providers and codecs',
    'logging-tck': 'Check console and file delivery',
    'hosting-tck': 'Check command and service lifetimes',
    'mediator-tck': 'Check dispatch and middleware ordering',
    'actors-tck': 'Check mailboxes, scheduling and receive programs',
    'eventing-tck': 'Check event storage and checkpoint integration',
    'auth-tck': 'Check policies and credential providers',
    'signalr-tck': 'Check protocol, hub and transport behavior',
    'openrpc-tck': 'Check codecs, references and validation',
    'notebooks-tck': 'Check notebook conversion and navigation',
  },
};
