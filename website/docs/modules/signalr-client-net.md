---
title: SignalR client on Scala Native
sidebar_label: signalr-client-net
---

import Module from '@site/src/components/Module';

Give a Scala Native program on Linux the network transport of the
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

On a machine with the liburing headers, add `-luring`. `kyo-net` compiles its
`io_uring` code when it finds them.

## Where it does not run

- **macOS.** The published `kyo-net` 1.0.0-RC7 opens no connection from Scala
  Native there
  ([getkyo/kyo#2283](https://github.com/getkyo/kyo/issues/2283)). The client
  refuses negotiate and the open with the cause `UnsupportedNetBackend`. It will
  run there after a Kyo release with the fix.
- **Windows.** `kyo-net` has no Scala Native backend for it, and a program with
  this module does not link
  ([issue 99](https://github.com/moonrockz/moon-lander-scala/issues/99)).

A program that uses the connection core with a `ClientTransport` of its
own depends on `signalr-client` only, and needs none of this.

The module brings in `moon-lander-signalr-net`, which chooses the network
backend for it and for [signalr-server-net](signalr-server-net.md). It has no
public API, so you do not add it yourself.

See [the network guide](../journeys/signalr-network.md#the-client-transport-on-scala-native)
for the network backend and the trusted certificates.
