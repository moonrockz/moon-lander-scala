#!/usr/bin/env bash
# Offline policy checks. No network request, sbt server or signing key is needed.
set -euo pipefail
scripts="$PWD/scripts/release"
fixture=$(mktemp -d)
trap 'rm -rf "$fixture"' EXIT
cd "$fixture"
export PATH="$fixture:$PATH"
export GITHUB_REPOSITORY=example/lander GITHUB_REF=refs/heads/main GITHUB_SHA=abcd EXPECTED_SHA=abcd
export VERSION=0.2.0
echo '## [0.2.0] - 2026-12-30' > CHANGELOG.md
cat > gh <<'STUB'
#!/usr/bin/env bash
case "$2" in
  'repos/example/lander/actions/workflows/ci.yml/runs?branch=main&event=push&head_sha=abcd')
    echo "${RESULT:-success}" ;;
  repos/example/lander/git/matching-refs/tags/v0.2.0)
    echo "${TAG:-refs/tags/v0.2.01}" ;;
  *) exit 1 ;;
esac
STUB
chmod +x gh

reject() {
  if "$@" > /dev/null 2>&1; then
    echo "Expected rejection of $*" >&2
    exit 1
  fi
}
bash "$scripts/check.sh"
reject env GITHUB_REF=refs/heads/topic bash "$scripts/check.sh"
reject env EXPECTED_SHA=defg bash "$scripts/check.sh"
reject env RESULT=failure bash "$scripts/check.sh"
reject env TAG=refs/tags/v0.2.0 bash "$scripts/check.sh"
reject env VERSION=0.2.0-SNAPSHOT bash "$scripts/check.sh"
echo 'ThisBuild / version := "0.2.0-SNAPSHOT"' > version.sbt
reject bash "$scripts/stage.sh" 0.2.0
reject bash "$scripts/stage.sh" 0.2.0-SNAPSHOT
mkdir -p target/sona-staging
touch target/sona-staging/partial
reject bash "$scripts/verify.sh" 0.2.0
