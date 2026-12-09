#!/usr/bin/env bash
# The last check before a StreamFlix release becomes Latest (.github/workflows/ship.yml).
#
#   bash streamflix/check-release.sh <tag>
#
# Downloads every file of the release and fails, so the release stays a pre-release, unless:
#   - the release is a pre-release (or already the Latest one, when it is checked again);
#   - it has the plugin, both Android apps, the iPhone/iPad app and the Windows and Linux update files;
#   - the plugin says the tag's version and is valid JavaScript;
#   - the Android apps pass check-apk.sh: StreamFlix's key, its package names, the tag's version, and
#     higher than the Latest release;
#   - the iPhone/iPad app is app.streamflix.ios with the tag's version;
#   - every latest*.yml names the tag's version and an installer of this release whose SHA-512 it
#     gives correctly (the Windows and Linux apps update from these);
#   - audit-release.py finds nothing private inside (keys, tokens, user-folder paths, personal e-mail).
# Needs gh (GH_TOKEN), jq, node, python3, openssl, and what check-apk.sh needs.
set -euo pipefail

tag=${1:?usage: check-release.sh <tag>}
version=${tag#v}
repo=${GITHUB_REPOSITORY:-ByteSizeData/streamflix}
here=$(cd "$(dirname "$0")" && pwd)
problems=0
err() { echo "::error::$*"; problems=$((problems + 1)); }

info=$(gh release view "$tag" --repo "$repo" --json isPrerelease,isDraft)
latest=$(gh api "repos/$repo/releases/latest" --jq .tag_name 2>/dev/null || true)
if [ "$(jq -r .isDraft <<<"$info")" = "true" ]; then err "$tag is a draft"; fi
if [ "$(jq -r .isPrerelease <<<"$info")" != "true" ] && [ "$latest" != "$tag" ]; then
  err "$tag is neither a pre-release nor the Latest release: an older live release is never shipped again"
fi

dir=$(mktemp -d)
trap 'rm -rf "$dir"' EXIT
gh release download "$tag" --repo "$repo" --dir "$dir"
cd "$dir"
echo "Files of $tag:"
ls -l

for f in dxbi.plugin.js streamflix-tv.apk streamflix-mobile.apk streamflix.ipa latest.yml latest-linux.yml; do
  [ -s "$f" ] || err "$f is missing from $tag"
done

if [ -s dxbi.plugin.js ]; then
  grep -qE "^ \* @version ${version//./\\.}[[:space:]]*$" dxbi.plugin.js || err "dxbi.plugin.js doesn't say @version $version"
  node --check dxbi.plugin.js || err "dxbi.plugin.js isn't valid JavaScript"
fi

newer=--newer
if [ "$latest" = "$tag" ]; then newer=""; fi
bash "$here/check-apk.sh" $newer "$tag" streamflix-tv.apk:app.streamflix.tv streamflix-mobile.apk:app.streamflix.mobile || err "the Android apps didn't pass (see above)"

if [ -s streamflix.ipa ]; then
  python3 - "$version" streamflix.ipa <<'PY' || err "streamflix.ipa isn't app.streamflix.ios $version"
import plistlib, sys, zipfile
version, ipa = sys.argv[1], sys.argv[2]
z = zipfile.ZipFile(ipa)
names = [n for n in z.namelist() if n.startswith("Payload/") and n.endswith(".app/Info.plist") and n.count("/") == 2]
if not names:
    sys.exit("no Payload/<app>.app/Info.plist")
p = plistlib.loads(z.read(names[0]))
print("streamflix.ipa:", p.get("CFBundleIdentifier"), p.get("CFBundleShortVersionString"))
sys.exit(0 if (p.get("CFBundleIdentifier"), p.get("CFBundleShortVersionString")) == ("app.streamflix.ios", version) else 1)
PY
fi

for y in latest*.yml; do
  [ -e "$y" ] || continue
  v=$(sed -n 's/^version: *//p' "$y" | tr -d "'\"\r")
  p=$(sed -n 's/^path: *//p' "$y" | tr -d "'\"\r")
  s=$(sed -n 's/^sha512: *//p' "$y" | tr -d "'\"\r")
  echo "$y: version $v, $p"
  [ "$v" = "$version" ] || err "$y says version '$v', not $version"
  if [ ! -s "$p" ]; then err "$y names $p, which isn't in $tag"; continue; fi
  [ "$(openssl dgst -sha512 -binary "$p" | base64 -w0)" = "$s" ] || err "$y gives a SHA-512 that isn't the one of $p: the app would refuse the download"
done

python3 "$here/audit-release.py" . || err "something that must not be published is in $tag (see above)"

if [ "$problems" -gt 0 ]; then
  echo "$problems problem(s): $tag stays a pre-release, and no device sees it."
  exit 1
fi
echo "$tag passes every check."
