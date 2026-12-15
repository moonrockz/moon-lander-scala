---
sidebar_position: 1
---

# User Journey Roadmap

We deliver `moon-lander-scala` incrementally through complete vertical **user journeys**,
following Moonbase's user-journey delivery practice.

```mermaid
journey
    title Journey 1 — Build and run a configured, observable Kyo app
    section Author
      Define AppName and TimeLimit: 5: Developer
      Declare layered config and profiles: 4: Developer
      Attach structured logging and diagnostics: 4: Developer
    section Verify
      Run kyo-test property laws and TCKs: 5: Developer
      Run Cucumber-Scala user-journey specs: 5: Developer
    section Operate
      Start hosted app and drain gracefully on signal: 5: Operator
```

## Delivery Waves

| Wave | User Journey | Modules |
| --- | --- | --- |
| **J0** | Walking skeleton (sbt 2, Kyo, `kyo-test`, `cucumber-scala`, Docusaurus, Mission Control factory) | `core`, `acceptance`, `website/` |
| **J1** | Build & run a configured, observable headless Kyo app | `core`, `diagnostics`, `config` (+ TCK), `logging`, `hosting` (+ TCK), `lander` |
| **J2** | In-process messaging, typed actors, and `eventing-scala` bridges | `mediator` (+ TCK), `actors` (+ TCK), `eventing` |
| **J3** | Real-time hubs & SignalR wire compatibility | `hubs`, `signalr` (+ TCK) |
| **J4+** | Authorization, Plugins (+ TCK), OpenRPC (+ TCK), Notebooks, Sigstore (+ TCK) | Dedicated modules per capability |
