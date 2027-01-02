#!/usr/bin/env bash
# Independent allowlist. Demos, compatibility fixtures, acceptance and the root stay private.
set -euo pipefail
version=${1:?provide the release version}
cd target/sona-staging
modules=(
  actors actors-tck auth auth-tck config config-tck core diagnostics eventing
  eventing-actors eventing-mediator eventing-tck
  hosting hosting-logging hosting-tck hubs logging logging-config logging-sinks logging-tck
  mediator mediator-tck notebooks notebooks-tck openrpc openrpc-tck signalr signalr-client
  signalr-server signalr-tck signalr-testkit testkit tui
)
artifacts=(
  moon-lander_3 moon-lander-browser_sjs1_3 moon-lander-tui-terminal_3
  moon-lander-signalr-client-net_native0.5_3
  moon-lander-signalr-net_native0.5_3
  moon-lander-signalr-server-net_native0.5_3
  moon-lander-tui-treesitter_3
)
for module in "${modules[@]}"; do
  artifacts+=("moon-lander-$module"_{3,sjs1_3,native0.5_3})
done

# Each of the four payloads has exactly three sidecars (signature, MD5 and SHA-1).
# Reject additional content even if every expected coordinate is present.
if [[ $(find . ! -type d | wc -l) -ne $((${#artifacts[@]} * 16)) ]]; then
  echo "Unexpected contents in Maven staging" >&2
  exit 1
fi
for id in "${artifacts[@]}"; do
  base="io/github/moonrockz/$id/$version/$id-$version"
  for file in "$base"{.pom,.jar,-sources.jar,-javadoc.jar}; do
    for part in "$file" "$file".{asc,md5,sha1}; do
      [[ -s $part && ! -L $part ]] || { echo "Missing or invalid $part" >&2; exit 1; }
    done
    gpg --batch --quiet --verify "$file.asc" "$file" 2>/dev/null ||
      { echo "Bad or missing signature for $file" >&2; exit 1; }
  done
  grep -Fxq "    <artifactId>$id</artifactId>" "$base.pom"
  grep -Fxq "    <version>$version</version>" "$base.pom"
  if grep -q 'SNAPSHOT' "$base.pom"; then
    echo "Snapshot in $base.pom" >&2
    exit 1
  fi
done
echo "Verified ${#artifacts[@]} signed Maven coordinates for $version"
