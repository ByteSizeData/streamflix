# StreamFlix

StreamFlix is [dx.bi](https://github.com/notdxbi/dxbi-stremio), a Netflix-style skin and set of apps
for [Stremio](https://www.stremio.com), under another name and with some changes of its own
([CHANGES.md](CHANGES.md)): Simkl, a steadier Android TV app, Thai subtitles. It is free software under
the same licence as dx.bi, the GNU General Public License version 3 or later ([LICENSE](../LICENSE),
[NOTICE.md](../NOTICE.md)). dx.bi's name and logo are dx.bi's; this copy uses neither. StreamFlix is
not affiliated with dx.bi, Stremio or any streaming service.

What you watch and where it comes from is your responsibility: follow the laws where you live.

## The apps

| For | File on the [latest release](https://github.com/ByteSizeData/streamflix/releases/latest) |
|---|---|
| An Android TV, Google TV or Fire TV box | `streamflix-tv.apk` |
| An Android phone or tablet | `streamflix-mobile.apk` |
| An iPad or iPhone (iOS / iPadOS 18 or later) | `streamflix.ipa` |

- **Android TV:** with the Downloader app, open
  `github.com/ByteSizeData/streamflix/releases/latest/download/streamflix-tv.apk` and install it.
- **Android phone or tablet:** open
  `github.com/ByteSizeData/streamflix/releases/latest/download/streamflix-mobile.apk` in the browser
  and install it.
- **iPad or iPhone:** the IPA isn't signed. Give it to a signing service or sideloading app
  (Signulous, SideStore, AltStore, Sideloadly), which signs it for your device and installs it.
  Torrents don't play on the device itself: debrid streams do, and torrents need Stremio's streaming
  server on a computer on the same Wi-Fi.

Then sign in to Stremio in the app, or add your addons to it. Nothing of that is in the app file:
sign-ins, addons and keys are typed on the device and stay there.

Something not working? Say so in this repository's [issues](https://github.com/ByteSizeData/streamflix/issues),
not to dx.bi. In the phone and iPad apps, Profile → **Report a problem** opens a new issue with the
app's version and the device filled in (it needs a free GitHub account; nothing is sent from the app).

## How it keeps itself current

1. **Stremio itself** is never out of date: the apps run Stremio's own web app, which updates on its
   own.
2. **The skin** (the plugin, most of what changes from release to release): every app looks at this
   repository's latest release when it opens, and every few hours after, and fetches a newer plugin
   by itself. It is used from the next start. Nothing to press, on Android and on iPad alike.
3. **The app itself:**
   - *Android:* the app says a new one is out. **Update** downloads it, and Android asks once more
     before it installs (Android gives a TV app no way round that question; the first time it also
     asks to allow StreamFlix to install apps). A phone on Android 12 or later installs without
     asking.
   - *iPad / iPhone:* Apple lets no app replace itself outside the App Store. The app says a new one
     is out and opens the release: sign and install the new `streamflix.ipa` over the old one with
     your signing service, and your sign-in and settings stay. Because of step 2 this is rarely
     urgent: only changes to the app's own code need it.
   - *Windows and Linux:* the installed app (the Windows setup, the Linux AppImage) downloads the new
     version by itself and installs it when it is next closed. The portable Windows .exe doesn't.
   - *Mac:* the app isn't signed with an Apple certificate, so macOS doesn't let it replace itself.
     It says a new one is out; install the new `.dmg` over the old one.
4. **New dx.bi versions:** the workflow [Follow dx.bi](../.github/workflows/follow-dxbi.yml) looks
   every six hours. When dx.bi has a new release it lays its changes over this branch, checks the
   scripts and runs the tests, and publishes a StreamFlix release of it, which goes through the same
   builds and checks as any other (below). When dx.bi's changes clash with StreamFlix's own it changes
   nothing and opens the issue "Follow dx.bi needs a hand": that merge needs doing by hand. To try
   such releases before the apps get them, set the repository variable `FOLLOW_HOLD` to `true`.

## Publishing an update (no computer needed)

1. The change is on the branch `streamflix` (pushed from anywhere: a computer, a Claude session, a
   pull request merged on github.com). New dx.bi versions arrive by themselves (above).
2. On github.com (a phone's browser works): this repository → **Actions** → **Release StreamFlix** →
   **Run workflow**. Type what's new if you like, and press the green **Run workflow**.
3. That's all. About 15 minutes later the release is Latest, and the apps take it as above. Watch it
   under Actions → **Ship a release**; a green tick at the end means it is out.

The release is first published as a **pre-release**, which no app looks at. "Ship a release" builds
every app from it, checks the whole release, and only then makes it the **Latest** release, the one
the apps update from. If any build or check fails, it stays a pre-release, nothing reaches any device,
and the run says what failed. After fixing the cause: **Re-run failed jobs** on that run.

"Hold" on Release StreamFlix builds and checks it but leaves it a pre-release, to try it first (the
APKs and the IPA are on its release page). To make it Latest afterwards: Actions → **Ship a release** →
Run workflow, with its tag and "build" off.

### If a release turns out bad

Actions → **Release StreamFlix** → Run workflow, with **back to** set to the last good release (for
example `v2.38.418`). Its code is published again under a new, higher version, through the same builds
and checks, and the apps take it like any update. (Android never installs a lower version, so going back
always means a newer number.) The branch keeps the bad change until it is fixed or reverted there.

### What the checks are

- The Android apps are signed with StreamFlix's key, and carry the one certificate every installed
  StreamFlix has (SHA-256 `911ef3f7…80ac38`): Android refuses an update signed by any other key.
- Every app carries the tag's version, and the Android apps are higher than the Latest release.
- Every file is there: the plugin, both Android apps, the iPhone/iPad app, the Windows and Linux
  installers with update files whose SHA-512 matches them, and the Mac apps.
- Nothing private is inside ([audit-release.py](audit-release.py)): no key material, no access token, no
  path in someone's user folder, no personal e-mail address. Words that must never appear can be added
  as the Actions secret `AUDIT_PRIVATE_WORDS` (one per line): the check reports a hit by number only.
- A live release is never changed: the builds attach only to pre-releases.

The Actions the workflows use are pinned to exact commits, and the machines, Java, Node, Gradle and
Xcode to exact versions, so a change on GitHub's side can't change a build unnoticed.

## How a release is made

The branch `streamflix` keeps dx.bi's name and dx.bi's version lines in its sources, so that dx.bi's
releases merge into it without a clash. A release is that branch with [brand.mjs](brand.mjs) run over
it (the name, the pictures in [art/](art), the version), committed under a tag: the tag holds exactly
the source the apps were built from. [release.mjs](release.mjs) does it: Release StreamFlix
([release.yml](../.github/workflows/release.yml)) runs it, then
[ship.yml](../.github/workflows/ship.yml) calls [android.yml](../.github/workflows/android.yml),
[apple.yml](../.github/workflows/apple.yml) and [desktop.yml](../.github/workflows/desktop.yml) and runs
[check-release.sh](check-release.sh). Each build can also be run by hand for a tag, with "attach" off to
only keep the files as an artifact. From a computer, the same:

```sh
node streamflix/release.mjs                 # GitHub builds, checks and ships the apps
node streamflix/release.mjs --apks          # the Android apps are built and signed here
node streamflix/release.mjs --hold          # built and checked, left a pre-release
```

Versions are dx.bi's with StreamFlix's own count in the last part: dx.bi 2.38.4 gives 2.38.401,
2.38.402 and so on; dx.bi 2.38.5 gives 2.38.501. Each must be higher than the Latest release's.

Android only installs an update signed with the same key as the app it replaces. For GitHub to build
the Android apps, the key goes into the repository's secrets (Settings → Secrets and variables →
Actions): `STREAMFLIX_KEYSTORE_B64` (the keystore file, base64-encoded) and
`STREAMFLIX_KEYSTORE_PASSWORD` (alias `streamflix`). Without them the workflow builds nothing. The IPA
and the desktop apps need no key. **Never replace the key:** every installed Android app would then refuse
all updates, and would have to be uninstalled (losing its sign-ins) to get StreamFlix again.

GitHub switches a scheduled workflow off after sixty days without activity in a public repository.
Follow dx.bi keeps itself on (it re-enables itself, and adds an empty "Keep-alive" commit after fifty
quiet days); if it is ever off anyway, switch it back on under Actions.

## What isn't here yet

- The iPad uses the iPhone app's screens, as dx.bi's does.
- The TV and the computer have no "Report a problem": problems from them go to this repository's
  issues by hand.
