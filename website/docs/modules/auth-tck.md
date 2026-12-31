---
title: Authorization contracts
sidebar_label: auth-tck
---

import Module from '@site/src/components/Module';

Check policy decisions separately from the external provider that authenticates a person or a request.

<Module name="auth-tck" />

## Run a reference suite

[Configure the Kyo test runner](../architecture/testing-and-tcks.md#module-contracts),
add the dependency above and put this suite under `src/test/scala`.

```scala
import moonrockz.lander.auth.tck.*
class PolicyTest extends AuthPolicyContract
```

The default suite uses the current policy authority. Override `authorityOf`
to evaluate a different implementation. Use `SignInProviderContract` to supply
valid, missing and rejected sign-ins. Use `AccessProviderContract` for API
credentials, including the issuer, audience and validity window. Passing
the policy suite alone gives no evidence about credential verification.

In this checkout, run `mise exec -- sbt "authTckJVM/testFull"`.
Replace `JVM` with `JS` or `Native` to exercise that target.
See the [auth module guide](auth.md) for production use.
