#!/usr/bin/env bash
# Stage locally by default. Only the release workflow supplies live signing credentials.
set -euo pipefail
version=${1:?provide the release version}
mode=${2:-dry-run}
[[ $version =~ ^0\.[0-9]+\.[0-9]+$ && $(cat version.sbt) == "ThisBuild / version := \"$version\"" ]] ||
  { echo "Expected a 0.x.y release matching version.sbt" >&2; exit 1; }
case "$mode" in
  dry-run) unset SONATYPE_USERNAME SONATYPE_PASSWORD PGP_SECRET PGP_PASSPHRASE ;;
  publish)
    [[ ${GITHUB_REF:-} == refs/heads/main && ${GITHUB_SHA:-} == "$(git rev-parse HEAD)" ]] || exit 1
    : "${PGP_SECRET:?}" "${PGP_PASSPHRASE:?}" "${SONATYPE_USERNAME:?}" "${SONATYPE_PASSWORD:?}"
    ;;
  *) exit 1 ;;
esac

# sbt 2 servers retain the environment they started with, including GNUPGHOME.
sbt shutdown >/dev/null 2>&1 || true
umask 077
GNUPGHOME=$(mktemp -d /tmp/lander-sign.XXXXXXXX)
export GNUPGHOME
cleanup() {
  sbt shutdown >/dev/null 2>&1 || true
  gpgconf --kill gpg-agent || true
  rm -rf "$GNUPGHOME"
}
trap cleanup EXIT
trap 'exit 1' INT TERM
if [[ $mode == dry-run ]]; then
  gpg --batch --pinentry-mode loopback --passphrase '' --quick-gen-key \
    'Moon Lander rehearsal <ci@moonrockz.invalid>' rsa2048 sign 1d
else
  echo allow-preset-passphrase > "$GNUPGHOME/gpg-agent.conf"
  if [[ $PGP_SECRET == *"BEGIN PGP PRIVATE KEY BLOCK"* ]]; then
    printf '%s\n' "$PGP_SECRET"
  else
    printf '%s' "$PGP_SECRET" | tr -d ' \r\n' | base64 --decode
  fi | gpg --batch --pinentry-mode loopback --passphrase-fd 3 --import 3<<<"$PGP_PASSPHRASE"
  preset="$(gpgconf --list-dirs libexecdir)/gpg-preset-passphrase"
  [[ -x $preset ]] || preset=/usr/lib/gnupg/gpg-preset-passphrase
  grips=$(gpg --list-secret-keys --with-colons --with-keygrip | awk -F: '/^grp:/{print $10}')
  [[ -n $grips ]] || exit 1
  for grip in $grips; do
    printf '%s' "$PGP_PASSPHRASE" | "$preset" --preset "$grip"
  done
  unset PGP_SECRET PGP_PASSPHRASE
fi

rm -rf target/sona-staging target/sona-bundle
sbt publishSigned
bash scripts/release/verify.sh "$version"
if [[ $mode == publish ]]; then
  sbt sonaRelease
fi
