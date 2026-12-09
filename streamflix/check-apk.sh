#!/usr/bin/env bash
# Checks StreamFlix APKs before they go anywhere near a release (android.yml, check-release.sh).
#
#   bash streamflix/check-apk.sh [--newer] <tag> <file>:<package> [<file>:<package> ...]
#
# Fails when an APK
#   - isn't validly signed, or is signed by anything but the one certificate every installed StreamFlix
#     carries ($SIGNER): Android refuses an update signed by another key;
#   - isn't the package it should be (app.streamflix.tv, app.streamflix.mobile);
#   - doesn't carry the tag's version (versionName X.Y.N, versionCode X*1000000 + Y*10000 + N, as
#     tv/app/build.gradle.kts makes it);
#   - with --newer: isn't higher than the Latest release's version. Android never installs a lower
#     version, so a release that isn't higher would reach no one.
# Needs ANDROID_HOME (build-tools: apksigner, aapt2), Java, and for --newer gh with GH_TOKEN.
set -euo pipefail

SIGNER=${SIGNER:-911ef3f7669574d79e5b05ed5001f9cf008404b654e0c52b012012398180ac38}
newer=false
if [ "${1:-}" = "--newer" ]; then newer=true; shift; fi
tag=${1:?usage: check-apk.sh [--newer] <tag> <file>:<package> ...}
shift
version=${tag#v}
if ! [[ "$version" =~ ^([0-9]+)\.([0-9]+)\.([0-9]+)$ ]]; then echo "::error::$tag is not a vX.Y.N tag"; exit 1; fi
code=$(( BASH_REMATCH[1] * 1000000 + BASH_REMATCH[2] * 10000 + BASH_REMATCH[3] ))

# build-tools 35.0.0 when the machine has it (its output is the one this reads), else the newest
bt="$ANDROID_HOME/build-tools/35.0.0"
[ -x "$bt/apksigner" ] || bt=$(ls -d "$ANDROID_HOME"/build-tools/*/ | sort -V | tail -1)
apksigner="${bt%/}/apksigner"
aapt2="${bt%/}/aapt2"

problems=0
err() { echo "::error::$*"; problems=$((problems + 1)); }

latest_code=0
if $newer; then
  repo=${GITHUB_REPOSITORY:-ByteSizeData/streamflix}
  latest=$(gh api "repos/$repo/releases/latest" --jq .tag_name 2>/dev/null || true)
  if [[ "${latest#v}" =~ ^([0-9]+)\.([0-9]+)\.([0-9]+)$ ]]; then
    latest_code=$(( BASH_REMATCH[1] * 1000000 + BASH_REMATCH[2] * 10000 + BASH_REMATCH[3] ))
    echo "The Latest release is $latest (version code $latest_code)."
  else
    echo "No Latest release yet."
  fi
fi

for spec in "$@"; do
  file=${spec%%:*}
  want=${spec#*:}
  echo "== $file"
  if [ ! -s "$file" ]; then err "$file is missing"; continue; fi

  if ! out=$("$apksigner" verify --verbose --print-certs "$file" 2>&1); then
    echo "$out"
    err "$file isn't validly signed (apksigner refuses it)"
    continue
  fi
  echo "$out" | grep -E "^Verified using|certificate (DN|SHA-256 digest)" || true
  digests=$(echo "$out" | grep -oE "certificate SHA-256 digest: [0-9a-f]{64}" | awk '{print $NF}' | sort -u)
  if [ "$digests" != "$SIGNER" ]; then
    err "$file is signed by $(echo "$digests" | tr '\n' ' ')instead of StreamFlix's certificate $SIGNER: installed apps would refuse it"
  fi

  badging=$("$aapt2" dump badging "$file" 2>/dev/null | head -n 1)
  echo "$badging"
  name=$(grep -oE "name='[^']*'" <<<"$badging" | head -n 1 | cut -d"'" -f2)
  vcode=$(grep -oE "versionCode='[0-9]+'" <<<"$badging" | cut -d"'" -f2)
  vname=$(grep -oE "versionName='[^']*'" <<<"$badging" | cut -d"'" -f2)
  [ "$name" = "$want" ] || err "$file is the package '$name', not $want"
  [ "$vname" = "$version" ] || err "$file says version '$vname', not $version"
  [ "$vcode" = "$code" ] || err "$file has version code '$vcode', not $code"
  if $newer && [ -n "$vcode" ] && [ "$vcode" -le "$latest_code" ]; then
    err "$file (version code $vcode) is not higher than the Latest release ($latest_code): Android would not install it"
  fi
done

if [ "$problems" -gt 0 ]; then
  echo "$problems problem(s) with the APKs."
  exit 1
fi
echo "The APKs are StreamFlix's, signed with its key, and carry version $version."
