#!/usr/bin/env bash
set -euo pipefail
[[ $GITHUB_REF == refs/heads/main && $GITHUB_SHA == "$EXPECTED_SHA" ]] ||
  { echo "Release requires the approved main commit" >&2; exit 1; }
[[ $VERSION =~ ^0\.[0-9]+\.[0-9]+$ ]] ||
  { echo "Invalid release version" >&2; exit 1; }
grep -Fq "## [$VERSION] - " CHANGELOG.md
endpoint="repos/$GITHUB_REPOSITORY/actions/workflows/ci.yml/runs"
query="branch=main&event=push&head_sha=$GITHUB_SHA"
[[ $(gh api "$endpoint?$query" --jq '.workflow_runs[0].conclusion') == success ]] ||
  { echo "The main push for $GITHUB_SHA needs green CI" >&2; exit 1; }
refs=$(gh api "repos/$GITHUB_REPOSITORY/git/matching-refs/tags/v$VERSION" --jq '.[].ref')
if grep -Fxq "refs/tags/v$VERSION" <<< "$refs"; then
  echo "Tag v$VERSION already exists" >&2
  exit 1
fi
