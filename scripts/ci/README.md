# CI scope

Run `mise exec -- scala-cli test scripts/ci --server=false --require-tests`
from the repository root for the Kyo contract tests. The fixtures supply
their own Git repositories, labels and job results.

To try a manual selection in Bash without GitHub credentials, run

```bash
work=$(mktemp -d)
echo '{}' > "$work/event"
GITHUB_EVENT_NAME=workflow_dispatch GITHUB_EVENT_PATH="$work/event" \
  GITHUB_OUTPUT="$work/output" CI_SLICES=js \
  mise exec -- scala-cli run scripts/ci --server=false -- select
```

Expect `selected=["linux","js"]` and an empty `suffix`. Actions passes the
selection and cache lookups as `STEPS` to `plan`, then job results as
`NEEDS` to `evaluate`. The final workflow step enforces `ok=true` after
saving the passes listed in `passed`.

Rehearsal.
