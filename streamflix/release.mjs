#!/usr/bin/env node
// Publishes a StreamFlix release of the branch as it stands.
//
//   node streamflix/release.mjs            on a computer, from a clean checkout of the pushed branch
//   node streamflix/release.mjs --ci       inside a workflow (Release StreamFlix, Follow dx.bi)
//
//   --apks          build the two Android apps here instead, signed with tv/keystore.properties, and
//                   attach them (otherwise GitHub builds them with the repository's signing secrets,
//                   .github/workflows/android.yml). Wants JAVA_HOME (a JDK 17 or newer) and
//                   tv/local.properties.
//   --notes "text"  what's new, for the release page
//   --hold          build and check it, but leave it a pre-release (ship it later by hand)
//   --base X.Y.Z    number it as if dx.bi were X.Y.Z when that is higher than the branch's dx.bi
//                   (for going back to older code under a version higher than the live one)
//   --dry           everything except pushing the tag and publishing
//
// A release is: this branch, with streamflix/brand.mjs run over it (the name, the pictures, the
// version), committed under a tag vX.Y.N, and published as a PRE-RELEASE, which no app looks at.
// Then GitHub's "Ship a release" (.github/workflows/ship.yml) builds every app from the tag, checks
// the whole release and only then makes it the Latest release: the apps look at that one only. The
// plugin attached to it reaches them by itself; the Android, Windows and Linux apps offer the new app.
//
// The version: dx.bi's X.Y.Z, then StreamFlix's own count for it in the last part: 2.38.4 gives
// 2.38.401, 2.38.402 … and dx.bi 2.38.5 gives 2.38.501. It must be higher than the Latest release's:
// Android never installs a lower version.
import { execFileSync } from "node:child_process";
import { readFileSync, existsSync, copyFileSync, rmSync, appendFileSync } from "node:fs";
import { join, dirname } from "node:path";
import { fileURLToPath } from "node:url";
import { tmpdir } from "node:os";

const root = join(dirname(fileURLToPath(import.meta.url)), "..");
const has = (name) => process.argv.includes(`--${name}`);
const option = (name) => { const i = process.argv.indexOf(`--${name}`); return i > 0 ? process.argv[i + 1] : null; };
const ci = has("ci"), dry = has("dry"), apks = has("apks"), hold = has("hold");
if (has("no-tv")) {
  console.error("release: --no-tv is gone: a release becomes Latest only with both Android apps in it.");
  process.exit(1);
}

const run = (cmd, args, opts = {}) => execFileSync(cmd, args, { cwd: root, encoding: "utf8", stdio: ["ignore", "pipe", "inherit"], ...opts }).trim();
const git = (...args) => run("git", args);
const say = (text) => console.log(`release: ${text}`);

// --remote name: the git remote that is StreamFlix's repository ("origin" in a clone of it). Every
// push and every release goes there and nowhere else, whatever other remotes the checkout has.
const remote = option("remote") || "origin";
const repo = (git("remote", "get-url", remote).match(/github\.com[:/]([^/]+\/[^/]+?)(?:\.git)?$/) || [])[1];
if (!repo || /^notdxbi\//i.test(repo)) {
  console.error(`release: the remote "${remote}" isn't StreamFlix's repository (${repo || "not a GitHub address"}). Pass --remote <name>.`);
  process.exit(1);
}

// Where StreamFlix's own history starts: dx.bi 2.38.4. Every commit of ours since must carry one of
// GitHub's no-reply addresses, never a person's own: the repository is public.
const DXBI_BASE = "b518bc2bc40593ec8eeccdc41ba931e7a4d07b1d";
const emails = git("log", "--first-parent", "--format=%ae%n%ce", `${DXBI_BASE}..HEAD`).split("\n").filter(Boolean);
const personal = [...new Set(emails.filter((e) => !e.endsWith("@users.noreply.github.com")))];
if (personal.length) {
  console.error(`release: ${personal.length} author address(es) on this branch aren't GitHub no-reply addresses. Nothing published.`);
  process.exit(1);
}
if (git("status", "--porcelain")) {
  console.error("release: the checkout has changes that aren't committed. Nothing published.");
  process.exit(1);
}

const base = (readFileSync(join(root, "dxbi.plugin.js"), "utf8").match(/^ \* @version (\d+)\.(\d+)\.(\d+)\s*$/m) || []).slice(1).map(Number);
if (base.length !== 3) { console.error("release: no @version X.Y.Z in dxbi.plugin.js"); process.exit(1); }
if (base[2] > 99) { console.error(`release: the plugin's version is already a StreamFlix one (${base.join(".")}): run this on the branch, not on a release`); process.exit(1); }
const higher = (a, b) => { for (let i = 0; i < 3; i++) if (a[i] !== b[i]) return a[i] > b[i]; return false; };
if (option("base")) {
  const asked = (option("base").match(/^v?(\d+)\.(\d+)\.(\d+)$/) || []).slice(1).map(Number);
  if (asked.length !== 3 || asked[2] > 99) { console.error(`release: --base wants dx.bi's X.Y.Z, like 2.38.4 (got ${option("base")})`); process.exit(1); }
  if (higher(asked, base)) { say(`numbered as dx.bi ${asked.join(".")} (the code is dx.bi ${base.join(".")})`); base.splice(0, 3, ...asked); }
}
const [major, minor, patch] = base;
const counts = git("ls-remote", "--tags", remote, `refs/tags/v${major}.${minor}.*`).split("\n")
  .map((line) => (line.match(/refs\/tags\/v\d+\.\d+\.(\d+)$/) || [])[1]).filter(Boolean).map(Number)
  .filter((n) => Math.floor(n / 100) === patch && n % 100 > 0).map((n) => n % 100);
const count = Math.max(0, ...counts) + 1;
if (count > 99) { console.error("release: ninety-nine StreamFlix releases of one dx.bi version is the limit of this numbering"); process.exit(1); }
const version = `${major}.${minor}.${patch * 100 + count}`;
const tag = `v${version}`;
const dxbi = `${major}.${minor}.${patch}`;
say(`StreamFlix ${version} (dx.bi ${dxbi}, StreamFlix release ${count} of it)`);

// Higher than the live release, or no device would ever install it
let live = "";
try { live = run("gh", ["api", `repos/${repo}/releases/latest`, "--jq", ".tag_name"], { stdio: ["ignore", "pipe", "ignore"] }); } catch (_) { /* no release yet */ }
const liveParts = live.replace(/^v/, "").split(".").map(Number);
if (liveParts.length === 3 && !higher(version.split(".").map(Number), liveParts)) {
  console.error(`release: ${version} isn't higher than the Latest release ${live}, so Android would never install it. Nothing published. (Going back to older code: Release StreamFlix with "back to", which gives that code a higher version.)`);
  process.exit(1);
}
if (process.env.GITHUB_OUTPUT) appendFileSync(process.env.GITHUB_OUTPUT, `tag=${tag}\nversion=${version}\n`);

// The release's own commit, made in a checkout of its own so this one stays as it is
const work = ci ? join(process.env.RUNNER_TEMP || tmpdir(), `streamflix-${version}`) : join(root, "..", `streamflix-release`);
if (existsSync(work)) { try { git("worktree", "remove", "--force", work); } catch (_) { rmSync(work, { recursive: true, force: true }); git("worktree", "prune"); } }
git("worktree", "add", "--detach", work, "HEAD");
const inWork = (cmd, args, opts = {}) => run(cmd, args, { cwd: work, ...opts });
say(inWork(process.execPath, ["streamflix/brand.mjs", "--version", version]));
inWork("git", ["add", "-A"]);
inWork("git", ["-c", "user.name=github-actions[bot]", "-c", "user.email=41898282+github-actions[bot]@users.noreply.github.com", "commit", "-q", "-m", `StreamFlix ${version}`, "-m", `The branch at ${git("rev-parse", "--short", "HEAD")} as it is released: streamflix/brand.mjs run over it (the name, the pictures, the version). The apps of this release are built from this commit.`]);
inWork("git", ["tag", "-f", tag]);

const notes = [
  option("notes"),
  `StreamFlix ${version} is dx.bi ${dxbi} with StreamFlix's changes ([what they are](https://github.com/${repo}/blob/streamflix/streamflix/CHANGES.md)).`,
  "Installed apps pick this up by themselves: the plugin within a few hours of the app being opened, and the Android, Windows and Linux apps then offer the new app. For a first install: **streamflix-tv.apk** for an Android TV box, **streamflix-mobile.apk** for an Android phone or tablet, **streamflix.ipa** for an iPhone or iPad (through a signing service or sideloading app), **StreamFlix-Setup-x64.exe** for Windows, **streamflix-mac-arm64.dmg** for a Mac with Apple silicon or **streamflix-mac-x64.dmg** for an Intel Mac, **streamflix-linux-x86_64.AppImage** for Linux.",
  "While this is marked Pre-release, its apps are being built and checked; it becomes the Latest release, the one the apps update to, only when every check has passed.",
].filter(Boolean).join("\n\n");

if (dry) {
  say(`dry run: ${tag} is made in ${work}, nothing pushed or published`);
} else {
  inWork("git", ["push", remote, tag]);
  inWork("gh", ["release", "create", tag, "dxbi.plugin.js", "--repo", repo, "--verify-tag", "--prerelease", "--title", `StreamFlix ${version}`, "--notes", notes]);
  say(`published ${tag} as a pre-release with the plugin (no app looks at it yet)`);
}

if (apks) {
  for (const file of ["keystore.properties", "local.properties"]) {
    if (!existsSync(join(root, "tv", file))) { console.error(`release: tv/${file} is needed to build the Android apps here`); process.exit(1); }
    copyFileSync(join(root, "tv", file), join(work, "tv", file));
  }
  say("building the Android apps (some minutes)");
  // (Windows runs a .bat through its shell, which wants the whole path, quoted)
  const gradle = process.platform === "win32" ? JSON.stringify(join(work, "tv", "gradlew.bat")) : "./gradlew";
  execFileSync(gradle, ["assembleTvRelease", "assembleMobileRelease", "--no-daemon", "--console=plain", "-q"], { cwd: join(work, "tv"), stdio: "inherit", shell: process.platform === "win32", env: { ...process.env, DXBI_UPDATE_REPO: repo } });
  const built = [["tv", "streamflix-tv.apk"], ["mobile", "streamflix-mobile.apk"]].map(([flavor, name]) => {
    const to = join(work, name);
    copyFileSync(join(work, "tv/app/build/outputs/apk", flavor, "release", `app-${flavor}-release.apk`), to);
    return to;
  });
  if (dry) say(`dry run: the APKs are in ${work}`);
  else { inWork("gh", ["release", "upload", tag, ...built, "--repo", repo, "--clobber"]); say(`attached ${built.map((f) => f.split(/[\\/]/).pop()).join(" and ")}`); }
}

if (!dry) {
  // GitHub builds the apps from the tag, checks everything and only then makes the release Latest
  // (.github/workflows/ship.yml). A release made inside a workflow doesn't start other workflows by
  // itself, so it is asked to run, from a computer just the same.
  inWork("gh", ["workflow", "run", "ship.yml", "--repo", repo, "--ref", "streamflix", "-f", `tag=${tag}`, "-f", `android=${!apks}`, "-f", `promote=${!hold}`]);
  say(`asked GitHub to build, check and ${hold ? "hold" : "ship"} ${tag}: Actions > Ship a release`);
}
say("done");
