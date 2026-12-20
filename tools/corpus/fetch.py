#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 The Papricot Authors
# SPDX-License-Identifier: AGPL-3.0-or-later
"""Downloads the test corpus listed in manifest.json and verifies every file.

Files go to $PAPRICOT_CORPUS, or ~/papricot-corpus, as <set>/<path>. Each one must match the git blob checksum the
manifest records; a file that does not is downloaded again, and the run fails if it still does not match. A file
listed with its own addresses is tried at each in turn: the publisher's may hold a newer version by now, the last is
an archived copy that never changes.
Running it again only checks what is there and fetches what is missing.

Usage:
  fetch.py             download what is missing, verify everything
  fetch.py --verify    verify only; never download
"""

import concurrent.futures
import hashlib
import json
import os
import sys
import urllib.parse
import urllib.request

HERE = os.path.dirname(os.path.abspath(__file__))


def corpus_dir():
    return os.environ.get("PAPRICOT_CORPUS") or os.path.expanduser("~/papricot-corpus")


def git_sha1(data):
    return hashlib.sha1(b"blob %d\0" % len(data) + data).hexdigest()


def matches(path, entry):
    if not os.path.isfile(path) or os.path.getsize(path) != entry["size"]:
        return False
    with open(path, "rb") as f:
        return git_sha1(f.read()) == entry["git_sha1"]


def addresses(source, entry):
    if "urls" in entry:
        return entry["urls"]
    remote_path = "/".join(p for p in (source["directory"], entry["path"]) if p)
    return ["https://raw.githubusercontent.com/{}/{}/{}".format(
        source["repository"], source["commit"], urllib.parse.quote(remote_path))]


def matching_download(source, entry):
    """The file's bytes from the first of its addresses that has exactly the version the manifest records."""
    problems = []
    for url in addresses(source, entry):
        try:
            request = urllib.request.Request(url, headers={"User-Agent": "corpus-fetch"})
            with urllib.request.urlopen(request, timeout=120) as response:
                data = response.read()
        except OSError as error:
            problems.append(f"{url}: {error}")
            continue
        if git_sha1(data) == entry["git_sha1"]:
            return data
        problems.append(f"{url}: checksum mismatch")
    raise ValueError(f"no address has {source['name']}/{entry['path']}: " + "; ".join(problems))


def download(source, entry, target):
    data = matching_download(source, entry)
    os.makedirs(os.path.dirname(target), exist_ok=True)
    temporary = target + ".part"
    with open(temporary, "wb") as f:
        f.write(data)
    os.replace(temporary, target)


def write_attribution(root, sets):
    lines = ["# Test corpus", "", "Downloaded by tools/corpus/fetch.py from the Papricot project. Sources and licenses:", ""]
    for s in sets:
        if "repository" in s:
            lines.append(f"- `{s['name']}/`: {s['attribution']}, {s['license']}, "
                         f"https://github.com/{s['repository']}/tree/{s['commit']}/{s['directory']}")
            continue
        lines.append(f"- `{s['name']}/`: {s['attribution']}, {s['license']}:")
        lines.extend(f"  - `{e['path']}`: {e['urls'][0]} (archived: {e['urls'][-1]})" for e in s["files"])
    with open(os.path.join(root, "ATTRIBUTION.md"), "w", encoding="utf-8") as f:
        f.write("\n".join(lines) + "\n")


def main(args):
    verify_only = args == ["--verify"]
    if args and not verify_only:
        print(__doc__)
        return 2
    with open(os.path.join(HERE, "manifest.json"), encoding="utf-8") as f:
        sets = json.load(f)["sets"]
    root = corpus_dir()
    os.makedirs(root, exist_ok=True)

    jobs = [(s, e, os.path.join(root, s["name"], e["path"])) for s in sets for e in s["files"]]
    missing = [job for job in jobs if not matches(job[2], job[1])]
    print(f"Corpus at {root}: {len(jobs) - len(missing)} of {len(jobs)} files present and verified.")
    if missing and verify_only:
        for _, entry, target in missing[:20]:
            print(f"MISSING or changed: {os.path.relpath(target, root)}")
        return 1

    failures = []
    if missing:
        print(f"Downloading {len(missing)} files ({sum(e['size'] for _, e, _ in missing) / 1e6:.1f} MB)...")
        with concurrent.futures.ThreadPoolExecutor(max_workers=16) as pool:
            futures = {pool.submit(download, *job): job for job in missing}
            for done, future in enumerate(concurrent.futures.as_completed(futures), 1):
                try:
                    future.result()
                except Exception as error:  # noqa: BLE001 - every failure is reported below
                    failures.append(f"{futures[future][0]['name']}/{futures[future][1]['path']}: {error}")
                if done % 500 == 0:
                    print(f"  {done} of {len(missing)}")
    write_attribution(root, sets)
    if failures:
        print(f"FAIL  {len(failures)} files could not be fetched:")
        for failure in failures[:20]:
            print(f"  {failure}")
        return 1
    print(f"OK    corpus complete: {len(jobs)} files verified against the manifest.")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
