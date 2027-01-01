---
title: SignalR client on Scala Native
sidebar_label: signalr-client-net
---

import Module from '@site/src/components/Module';

Give a Scala Native program on Linux or macOS the network transport of the
[SignalR client](signalr-client.md).

<Module />

## Connect to a hub

```scala
import kyo.*
import moonrockz.lander.signalr.HubUrl
import moonrockz.lander.signalr.client.*

def connect(url: HubUrl) =
  HubConnection.connect(url)(using new KyoNetTransport())
```

`KyoNetTransport` has the name and the package of the JVM transport, so the same
source compiles for both targets. The JVM has it in
[signalr-client](signalr-client.md).

## Link the program

The transport brings C sources of `kyo-net` that need OpenSSL. Install its
headers, and link its libraries:

```scala
nativeConfig ~= (_.withLinkingOptions(_ ++ Seq("-lssl", "-lcrypto")))
```

- On macOS, install `openssl@3` with Homebrew. Add `-I<prefix>/include` to the
  compile options and `-L<prefix>/lib` to the linking options, where
  `brew --prefix openssl@3` prints the prefix.
- On a Linux machine with the liburing headers, add `-luring`. `kyo-net` compiles
  its `io_uring` code when it finds them.

Windows has no transport, because `kyo-net` 1.0.0-RC7 has no backend for it
there. A program that uses the connection core with a `ClientTransport` of its
own depends on `signalr-client` only, and needs none of this.

See [the network guide](../journeys/signalr-network.md#the-client-transport-on-scala-native)
for the network backend and the trusted certificates.
