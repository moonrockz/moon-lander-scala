---
title: Shared test helpers
sidebar_label: testkit
---

import Module from '@site/src/components/Module';

Use these helpers in Kyo tests to separate broken fixtures from unexpected application results.

<Module name="testkit" />

## Require a fixture and assert the result

```scala
import kyo.Result
import kyo.test.Test
import moonrockz.lander.testkit.{Assertions, mustHave}

class LookupTest extends Test[Any] with Assertions:
  "a lookup returns the fixture" in {
    val expected = mustHave(Vector("Ada").headOption)
    val result = Result.succeed(expected)
    assert(succeeded(result) == "Ada")
  }
```

`mustHave` throws if the fixture is absent. Use `must` for a fixture built
with a typed result. For the operation under test, `succeeded` extracts a
success and `failed` distinguishes a typed failure from a panic.

For asynchronous checks, coordinate with a promise or use `Waits.eventually`
with a bounded number of attempts. See [testing across languages](../architecture/testing-and-tcks.md)
for the separate shared-case workflow.
