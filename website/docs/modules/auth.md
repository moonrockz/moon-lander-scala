---
title: Authorization
sidebar_label: auth
---

import Module from '@site/src/components/Module';

Use this module to separate the identity that signed in from the access an API request presents.

<Module name="auth" />

## Identify the intended resource server

```scala
import moonrockz.lander.auth.*

val reports = for
  issuer <- Issuer.parse("https://issuer.example")
  audience <- Audience.parse("reports")
yield Profile(issuer, audience)
```

This describes the expected issuer and audience. It does not verify a token.
Use a `SignInProvider` for identity and an `AccessProvider` for API access.
Map claims with `Profile.fromVerified` only after verification.

Give `Authority.decide` verified access and a validated policy. Check the
decision at the operation that needs permission, including each protected
stream item. Avoid recording raw credentials in diagnostics.

Follow [report authorization](../journeys/authorization.md)
or [test a provider](auth-tck.md).
