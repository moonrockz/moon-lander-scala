---
title: SignalR server on Scala Native
sidebar_label: signalr-server-net
---

import Module from '@site/src/components/Module';

Give a Scala Native program on Linux the network listener of the
[SignalR server](signalr-server.md).

<Module />

## Serve a hub

```scala
import kyo.{Hub as _, *}
import moonrockz.lander.hubs.Hub
import moonrockz.lander.signalr.server.*

def serve(address: BindAddress, hub: Hub, options: ServerOptions) =
  HubServer.bind(address, hub, options)
```

`HubServer` and `HubHosting` have the names and the package of the JVM ones,
so the same source compiles for both targets. The JVM has them in
[signalr-server](signalr-server.md).

## Link the program

The listener brings C sources of `kyo-net` that need OpenSSL. Install its
headers, and link its libraries:

```scala
nativeConfig ~= (_.withLinkingOptions(_ ++ Seq("-lssl", "-lcrypto")))
```

On a machine with the liburing headers, add `-luring`. `kyo-net` compiles its
`io_uring` code when it finds them.

## Set a limit for the memory

A Scala Native program takes all memory of the machine when nothing limits it.
Set `GC_MAXIMUM_HEAP_SIZE`, for example to `1G`, in the environment of the
server. See [the network guide](../journeys/signalr-network.md#the-listener-on-scala-native)
for what a server needs.

## Where it does not run

- **macOS.** The published `kyo-net` 1.0.0-RC7 opens no connection from Scala
  Native there
  ([getkyo/kyo#2283](https://github.com/getkyo/kyo/issues/2283)). `bind` fails
  with `ServerError.UnsupportedBackend` and takes no port.
- **Windows.** `kyo-net` has no Scala Native backend for it, and a program with
  this module does not link
  ([issue 99](https://github.com/moonrockz/moon-lander-scala/issues/99)).

A program that has a listener of its own gives its requests to `HubEndpoint`
of `signalr-server`, and needs none of this.

The module and [signalr-client-net](signalr-client-net.md) share one more
artifact, `moon-lander-signalr-net`. It chooses the network backend for both and
has no public API, so you do not add it yourself.
