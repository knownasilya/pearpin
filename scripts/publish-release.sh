#!/usr/bin/env bash
# Build a release on this machine and publish it to ilyaradchenko.com/apps/pearpin, where
# installed phones look for updates (Updater.kt). GitHub isn't involved, so no Actions minutes
# are used. The same setup as Workman's Bible.
#
# Usage:
#   scripts/publish-release.sh                   # version from package.json
#   scripts/publish-release.sh 0.6.0             # explicit version (a "-" makes a prerelease)
#   scripts/publish-release.sh --draft           # upload only; publish it in Dashboard → Apps
#   scripts/publish-release.sh --notes "What changed"
#   scripts/publish-release.sh --skip-build      # upload what's already in dist-release/
#
# Needs the site's APP_RELEASES_TOKEN, from the environment or, on macOS, the login keychain:
#   security add-generic-password -a "$USER" -s pearpin-releases -w   # prompts for it
# Sign with the release keystore (android/keystore.properties): phones only accept an update
# signed with the same key as the installed app.

set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
SITE="${RELEASES_SITE:-https://ilyaradchenko.com}"
SLUG="pearpin"

version=""
draft=0
skip_build=0
notes=""
while [[ $# -gt 0 ]]; do
  case "$1" in
    --draft) draft=1 ;;
    --skip-build) skip_build=1 ;;
    --notes) notes="${2:?--notes needs text}"; shift ;;
    -h|--help) sed -n '2,16p' "$0"; exit 0 ;;
    -*) echo "error: unknown option $1" >&2; exit 1 ;;
    *) version="${1#v}" ;;
  esac
  shift
done

cd "$ROOT_DIR"
[[ -n "$version" ]] || version="$(node -p "require('./package.json').version")"
if ! [[ "$version" =~ ^[0-9]+\.[0-9]+\.[0-9]+(-[0-9A-Za-z.-]+)?$ ]]; then
  echo "error: '$version' isn't a version like 1.2.3 or 1.3.0-beta.1" >&2
  exit 1
fi

token="${APP_RELEASES_TOKEN:-}"
if [[ -z "$token" ]] && command -v security > /dev/null; then
  token="$(security find-generic-password -s pearpin-releases -w 2> /dev/null || true)"
fi
if [[ -z "$token" ]]; then
  echo "error: set APP_RELEASES_TOKEN (or save it in the keychain, see the top of this script)" >&2
  exit 1
fi

out="$ROOT_DIR/dist-release"
mkdir -p "$out"
apk="$out/pearpin-$version-android.apk"

if [[ "$skip_build" == 0 ]]; then
  if [[ ! -f android/keystore.properties && -z "${PEARPIN_KEYSTORE:-}" ]]; then
    echo "warning: no release keystore; this build is signed with the debug key and won't update" >&2
    echo "         phones that have a release-signed install." >&2
  fi
  [[ -d android/app/libs/bare-kit ]] || scripts/fetch-bare-kit.sh
  echo "==> building pearpin $version (APK, this takes a few minutes)…"
  (cd android && PEARPIN_VERSION="$version" ./gradlew assembleRelease --console=plain)
  cp android/app/build/outputs/apk/release/app-release.apk "$apk"
fi
[[ -f "$apk" ]] || { echo "error: $apk not found" >&2; exit 1; }

name="$(basename "$apk")"
echo "==> uploading $name ($(du -h "$apk" | cut -f1))…"
curl -fsS --retry 3 -T "$apk" \
  -H "Authorization: Bearer $token" -H "Content-Type: application/octet-stream" \
  "$SITE/resources/apps/$SLUG/releases/$version/files/$name" > /dev/null

if [[ "$draft" == 1 ]]; then
  echo
  echo "==> $version uploaded as a draft. Publish it under Dashboard → Apps → pearpin."
  exit 0
fi

# Without --notes, send no notes, so re-publishing keeps the ones already there.
body="$(node -e 'console.log(JSON.stringify(process.argv[1] ? { notes: process.argv[1] } : {}))' "$notes")"
curl -fsS -H "Authorization: Bearer $token" -H "Content-Type: application/json" -d "$body" \
  "$SITE/resources/apps/$SLUG/releases/$version/publish" > /dev/null

echo
echo "==> published $version: $SITE/apps/$SLUG"
if [[ "$version" == *-* ]]; then
  echo "    a prerelease: only phones with ⋮ › Updates › Beta releases on get it"
else
  echo "    phones pick it up from $SITE/apps/$SLUG/releases/latest.json"
fi
