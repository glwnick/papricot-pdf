#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 The Papricot Authors
# SPDX-License-Identifier: AGPL-3.0-or-later
"""Has veraPDF tell which documents made for archives (PDF/A) still are after each kind of change (docs/adr/0081-pdf-a-after-changes.md).

CorpusArchiveTest makes every kind of change to files of the corpus and leaves them on each device as CHANGE/PATH. Of those whose
original is valid, a file that no longer is fails the check, unless archive-known-differences.tsv says that this change
breaks this rule in this part of the standard, and why.

Usage: check-archive.py [--report] [--folder FOLDER]   (devices from `adb devices`; run after the device tests)
With --report, prints how many files of each part stay valid after each change; with --folder, checks the pulled FOLDER instead.
"""

import collections
import concurrent.futures
import json
import os
import subprocess
import sys
import tempfile

# Importing a sibling script must not leave a bytecode cache in the source tree.
sys.dont_write_bytecode = True
HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
from fetch import verapdf_command  # noqa: E402

ADB = os.path.join(os.environ.get("ANDROID_HOME") or os.path.expanduser("~/Android/Sdk"), "platform-tools", "adb")
CORPUS = os.path.expanduser("~/papricot-corpus")
KNOWN = os.path.join(HERE, "archive-known-differences.tsv")
ON_DEVICE = "/data/local/tmp/papricot-archive"
# Changes that draw something, for which the list of known differences says "drawing".
DRAWING = ("ink-", "mark-", "shape-", "line-", "note-", "textbox-", "stamp-", "signature-", "pagetext-", "flattened-", "redacted", "signed")
# What stands for a rule where the file no longer says that it is of the part.
UNCLAIMED = "unclaimed"
# The same where veraPDF gives up.
UNREAD = "unread"
# Fewest valid originals, and fewest changes, of a complete run.
MIN_ORIGINALS = 50
MIN_CHANGES = 50


def judged(folder, paths):
    """What veraPDF says of each of [paths] in [folder]: its profile and the rules it breaks, or None if it cannot be read."""
    with tempfile.NamedTemporaryFile("w+", suffix=".json") as report:
        command = [*verapdf_command(), "--format", "json", "--loglevel", "0", "--maxfailuresdisplayed", "1", "--recurse", "."]
        # It exits with a code of its own once a file is not valid.
        subprocess.run(command, cwd=folder, stdout=report, stderr=subprocess.DEVNULL, timeout=1800)
        report.seek(0)
        jobs = json.load(report)["report"]["jobs"]
    found = {}
    for job in jobs:
        path = os.path.relpath(os.path.realpath(os.path.join(folder, job["itemDetails"]["name"])), os.path.realpath(folder))
        results = job.get("validationResult")
        if not results:
            found[path] = None
            continue
        rules = {f"{rule['clause']}-{rule['testNumber']}": rule["description"] for rule in results[0]["details"]["ruleSummaries"]}
        found[path] = (results[0]["profileName"].split(" ")[0], {} if results[0]["compliant"] else rules)
    return {path: found.get(path) for path in paths}


def files_in(folder):
    return sorted(os.path.relpath(os.path.join(at, name), folder)
                  for at, _, names in os.walk(folder) for name in names if name.endswith(".pdf"))


def originals(paths):
    """The same of the corpus's own files."""
    with tempfile.TemporaryDirectory() as folder:
        for path in paths:
            link = os.path.join(folder, path)
            os.makedirs(os.path.dirname(link), exist_ok=True)
            with open(os.path.join(CORPUS, path), "rb") as source, open(link, "wb") as copy:
                copy.write(source.read())
        return judged(folder, paths)


def known_differences():
    with open(KNOWN, encoding="utf-8") as file:
        lines = [line.rstrip("\n").split("\t") for line in file if line.strip() and not line.startswith("#")]
    return {(change, part, rule) for change, part, rule, _ in lines}


def matching(known, change, part, rule):
    """The entry of [known] that explains [rule] broken in [part] by [change]: a name ending in * is the start of several."""
    for entry in known:
        name, of, broken = entry
        if name == "drawing":
            named = change.startswith(DRAWING)
        else:
            named = change.startswith(name[:-1]) if name.endswith("*") else change == name
        if named and broken == rule and (part.startswith(of[:-1]) if of.endswith("*") else part == of):
            return entry
    return None


def check(folder, with_report, known, used):
    """What is wrong in [folder]; adds the entries of [known] that explain anything to [used]."""
    paths = files_in(folder)
    changes = sorted({path.split(os.sep)[0] for path in paths})
    with concurrent.futures.ThreadPoolExecutor(2) as pool:
        before = pool.submit(originals, sorted({path.split(os.sep, 1)[1] for path in paths}))
        after = pool.submit(judged, folder, paths)
        before, after = before.result(), after.result()
    valid = {path: result[0] for path, result in before.items() if result and not result[1]}
    problems, kept, broken, texts = [], collections.Counter(), collections.defaultdict(collections.Counter), {}
    if len(valid) < MIN_ORIGINALS or len(changes) < MIN_CHANGES:
        problems.append(f"only {len(valid)} valid originals and {len(changes)} changes")
    for path in paths:
        change, name = path.split(os.sep, 1)
        if name not in valid:
            continue
        part, now = valid[name], after[path]
        if now is None:
            now = (part, {UNREAD: "veraPDF does not come to an end"})
        if now[0] != part or "6.7.2-1" in now[1]:
            now = (part, {UNCLAIMED: "It no longer says that it is made for archives"})
        kept[change, part] += not now[1]
        texts.update(now[1])
        for rule in now[1]:
            broken[change, part][rule] += 1
            entry = matching(known, change, part, rule)
            used.add(entry)
            if entry is None:
                problems.append(f"{path}: breaks {rule} of {part}: {now[1][rule]}")
    if with_report:
        report(changes, collections.Counter(valid.values()), kept, broken, texts)
    return problems, len(valid), len(changes), sum(kept.values()), sum(1 for path in paths if path.split(os.sep, 1)[1] in valid)


def report(changes, parts, kept, broken, texts):
    print("change".ljust(38) + "".join(f"{part} ({count})".rjust(14) for part, count in sorted(parts.items())))
    for change in changes:
        print(change.ljust(38) + "".join(str(kept[change, part]).rjust(14) for part in sorted(parts)))
    rules = collections.defaultdict(set)
    for (change, part), counts in broken.items():
        for rule in counts:
            rules[part, rule].add(change)
    for (part, rule), of in sorted(rules.items()):
        print(f"\n{part} {rule}: {texts[rule]}\n    {', '.join(sorted(of))}")


def main(arguments):
    with_report = "--report" in arguments
    arguments = [argument for argument in arguments if argument != "--report"]
    if arguments[:1] == ["--folder"] and len(arguments) == 2:
        return told({arguments[1]: arguments[1]}, with_report)
    if arguments:
        print(__doc__)
        return 2
    listed = subprocess.run([ADB, "devices"], stdout=subprocess.PIPE, text=True, check=True).stdout.splitlines()[1:]
    serials = [line.split()[0] for line in listed if line.endswith("\tdevice")]
    if not serials:
        sys.exit("FAIL: no device is connected")
    with tempfile.TemporaryDirectory() as root:
        folders = {serial: os.path.join(root, serial) for serial in serials}
        for serial, folder in folders.items():
            pulled = subprocess.run([ADB, "-s", serial, "pull", ON_DEVICE, folder], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
            if pulled.returncode != 0:
                sys.exit(f"FAIL: {serial}: it left no documents")
        return told(folders, with_report)


def told(folders, with_report):
    failed = False
    known, used = known_differences(), set()
    for name, folder in folders.items():
        problems, originals_count, changes, kept, total = check(folder, with_report, known, used)
        failed |= bool(problems)
        for problem in problems:
            print(f"      {problem}")
        print(f"{'FAIL' if problems else 'OK  '}  {name}: {changes} changes to {originals_count} files for archives, "
              f"{kept} of {total} still valid, {'some others not explained' if problems else 'the others explained'}")
    # Over all devices, as they write pictures differently: only later ones give a JPEG a color profile.
    for entry in sorted(known - used):
        failed = True
        print(f"FAIL  archive-known-differences.tsv: nothing breaks as '{' '.join(entry)}' says")
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
