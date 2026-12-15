#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."
source_repo=${1:?Pass a local moon-lander Git checkout}
revision=$(awk '$1 == "commit:" {print $2; exit}' openspec/port.yaml)
[[ $revision =~ ^[0-9a-f]{40}$ ]]
workspace=$(mktemp -d)
trap 'rm -rf "$workspace"' EXIT
git -C "$source_repo" archive "$revision" pkgs/core pkgs/config | tar -x -C "$workspace"
cp -R scripts/tck/moonbit "$workspace/runner"
cp modules/acceptance/src/test/resources/features/tck/*.feature "$workspace/runner/"
echo 'members = ["./pkgs/core", "./pkgs/config", "./runner"]' > "$workspace/moon.work"
echo "Running MoonSpec against moon-lander@$revision"
(cd "$workspace/runner" && moon test . --target js) | tee "$workspace/results"
grep '^@case\.' "$workspace/results" | LC_ALL=C sort > "$workspace/executed"
diff -u modules/acceptance/src/test/resources/features/tck/required.txt "$workspace/executed"
