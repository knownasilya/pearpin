#!/usr/bin/env bash
# Bump the version in package.json (the app's versionName; versionCode is
# derived from it as major*1_000_000 + minor*1_000 + patch).
#
# Usage:
#   scripts/release-android.sh                # bumps patch (default)
#   scripts/release-android.sh patch          # 0.1.2 -> 0.1.3
#   scripts/release-android.sh minor          # 0.1.2 -> 0.2.0
#   scripts/release-android.sh major          # 0.1.2 -> 1.0.0
#   scripts/release-android.sh 1.2.3          # explicit version (1.3.0-beta.1 for a prerelease)
#
# Then publish it with npm run release:publish.

set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
PKG="$ROOT_DIR/package.json"

bump="${1:-patch}"
current="$(node -p "require('$PKG').version")"
IFS='.' read -r cur_major cur_minor cur_patch <<< "${current%%-*}"

case "$bump" in
  patch) new="$cur_major.$cur_minor.$((cur_patch + 1))" ;;
  minor) new="$cur_major.$((cur_minor + 1)).0" ;;
  major) new="$((cur_major + 1)).0.0" ;;
  [0-9]*.[0-9]*.[0-9]*) new="${bump#v}" ;;
  *)
    echo "error: unknown bump '$bump' (expected: patch | minor | major | X.Y.Z)" >&2
    exit 1
    ;;
esac

IFS='.' read -r new_major new_minor new_patch <<< "${new%%-*}"
echo "==> $current -> $new  (versionCode $((new_major * 1000000 + new_minor * 1000 + new_patch)))"

NEW="$new" node -e '
  const fs = require("fs")
  for (const f of process.argv.slice(1)) {
    const j = JSON.parse(fs.readFileSync(f, "utf8"))
    j.version = process.env.NEW
    if (j.packages && j.packages[""]) j.packages[""].version = process.env.NEW
    fs.writeFileSync(f, JSON.stringify(j, null, 2) + "\n")
  }' "$PKG" "$ROOT_DIR/package-lock.json"
