#!/usr/bin/env python3
"""Looks inside a release's files for things that must never be published.

    python3 streamflix/audit-release.py <folder or files...>

Fails (exit 1) when it finds any of:
  - key material: a private key block, a Java keystore, a keystore or certificate file inside an app;
  - an access token (GitHub, AWS);
  - a path inside someone's user folder (C:\\Users\\<name>, /Users/<name>, /home/<name>), which a build
    made on a person's computer can carry;
  - a personal e-mail address (Gmail, Outlook, iCloud and the like);
  - one of the words in the environment variable AUDIT_PRIVATE_WORDS (one per line), if it is set: an
    Actions secret, so the words themselves are never in this public repository. A hit is reported by
    its number in that list, never by the word.

Known harmless hits (a library's own build path, an example address) are listed in audit-allow.txt
beside this script. The APKs and the IPA are opened and every file inside them is read; the plugin and
the update files are read as they are. The desktop installers are compressed archives and are left to
the checks of the source they are built from (this public repository, on GitHub's machines).
"""
import os
import re
import sys
import zipfile

HERE = os.path.dirname(os.path.abspath(__file__))

KEY_FILE = re.compile(r"\.(jks|keystore|p12|pfx|pem|key|p8|mobileprovision)$", re.I)
PATTERNS = [
    ("a private key", re.compile(rb"-----BEGIN (?:[A-Z0-9]+ )*PRIVATE KEY-----")),
    ("a GitHub token", re.compile(rb"\b(?:ghp|gho|ghu|ghs|ghr)_[A-Za-z0-9]{36}\b|\bgithub_pat_[A-Za-z0-9_]{50,}")),
    ("an AWS key", re.compile(rb"\bAKIA[0-9A-Z]{16}\b")),
]
USER_PATHS = [
    re.compile(rb"\b[A-Za-z]:(?:\\\\|\\|/)Users(?:\\\\|\\|/)([A-Za-z0-9._ -]{2,40}?)(?=\\|/)"),
    re.compile(rb"(?<![A-Za-z0-9_])/Users/([A-Za-z0-9._-]{2,40})/"),
    re.compile(rb"(?<![A-Za-z0-9_])/home/([A-Za-z0-9._-]{2,40})/"),
]
EMAIL = re.compile(rb"[A-Za-z0-9._%+-]{1,64}@(?:gmail|googlemail|outlook|hotmail|live|yahoo|icloud|me|mac|proton|protonmail|pm|aol|gmx)\.(?:com|me|net|de|co\.uk)\b", re.I)

# Folder names that belong to build machines or are placeholders, not people
NOT_A_PERSON = {b"runner", b"runneradmin", b"public", b"default", b"all users", b"shared", b"user", b"username",
                b"you", b"yourname", b"your-name", b"name", b"me", b"admin", b"administrator", b"builder", b"build",
                b"travis", b"circleci", b"vsts", b"jenkins", b"ubuntu", b"root", b"xxx", b"foo", b"example"}


def load_allow():
    allow = set()
    path = os.path.join(HERE, "audit-allow.txt")
    if os.path.exists(path):
        for line in open(path, encoding="utf-8"):
            line = line.strip()
            if line and not line.startswith("#"):
                allow.add(line.encode("utf-8").lower())
    return allow


def private_words():
    words = [w.strip() for w in os.environ.get("AUDIT_PRIVATE_WORDS", "").splitlines() if w.strip()]
    return [re.compile(rb"(?<![A-Za-z0-9])" + re.escape(w.encode("utf-8")) + rb"(?![A-Za-z0-9])", re.I) for w in words]


ALLOW = load_allow()
WORDS = private_words()


def scan(name, data, found):
    for what, pattern in PATTERNS:
        if pattern.search(data):
            found.append(f"{name}: {what}")
    if data[:4] == b"\xfe\xed\xfe\xed":
        found.append(f"{name}: a Java keystore")
    for pattern in USER_PATHS:
        for m in pattern.finditer(data):
            user = m.group(1).strip().lower()
            if user in NOT_A_PERSON or user in ALLOW or m.group(0).lower() in ALLOW:
                continue
            found.append(f"{name}: a user-folder path ({m.group(0)[:60].decode('utf-8', 'replace')}...)")
            break
    for m in EMAIL.finditer(data):
        if m.group(0).lower() in ALLOW:
            continue
        found.append(f"{name}: a personal e-mail address ({m.group(0).decode('utf-8', 'replace')})")
        break
    for i, pattern in enumerate(WORDS, 1):
        if pattern.search(data):
            found.append(f"{name}: private word number {i} of AUDIT_PRIVATE_WORDS")


def audit(path, found):
    base = os.path.basename(path)
    lower = base.lower()
    if lower.endswith((".apk", ".ipa", ".aab", ".zip")):
        with zipfile.ZipFile(path) as z:
            for info in z.infolist():
                if info.is_dir():
                    continue
                inner = f"{base}!{info.filename}"
                if KEY_FILE.search(info.filename):
                    found.append(f"{inner}: a key or certificate file")
                scan(inner, z.read(info), found)
        return True
    if lower.endswith((".js", ".yml", ".yaml", ".json", ".txt", ".md", ".css", ".html")):
        with open(path, "rb") as f:
            scan(base, f.read(), found)
        return True
    if KEY_FILE.search(lower):
        found.append(f"{base}: a key or certificate file")
        return True
    return False


def main(args):
    if not args:
        print(__doc__)
        return 2
    files = []
    for a in args:
        if os.path.isdir(a):
            files += [os.path.join(a, f) for f in sorted(os.listdir(a)) if os.path.isfile(os.path.join(a, f))]
        else:
            files.append(a)
    found = []
    for f in files:
        print(("read      " if audit(f, found) else "not read  ") + os.path.basename(f))
    if WORDS:
        print(f"(also looked for the {len(WORDS)} private words of AUDIT_PRIVATE_WORDS)")
    if found:
        print("")
        for line in found:
            print(f"FOUND  {line}")
        print(f"\n{len(found)} thing(s) that must not be published. Nothing was made Latest.")
        return 1
    print("\nNothing that must not be published.")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
