#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 The Papricot Authors
# SPDX-License-Identifier: AGPL-3.0-or-later
"""Checks the corpus files whose pages CorpusPagesTest changed on each connected device (docs/adr/0064-page-changes.md).

The test copies, moves, turns, inserts and deletes pages of every corpus file and saves it in /data/local/tmp/papricot-pages
under its path in the corpus: NAME.pdf, with NAME.json saying which page of the original each page is. This script pulls them
and checks each: qpdf finds it no worse than the original, with the pages it should have, and Poppler draws the first pages
that were only moved as it draws them in the original, and the turned one turned.

Explained failures are in pages-known-differences.tsv (path, problem, reason); any other fails the check, and so does a
listed one that no longer happens.

Usage: check-pages.py   (devices from `adb devices`; run after the device tests)
"""

import hashlib
import json
import os
import re
import shutil
import subprocess
import sys
import tempfile
from concurrent.futures import ProcessPoolExecutor

# Importing a sibling script must not leave a bytecode cache in the source tree.
sys.dont_write_bytecode = True
HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
from PIL import Image, ImageChops  # noqa: E402
from fetch import corpus_dir  # noqa: E402
from roundtrip import no_worse, run  # noqa: E402

ROOT = os.path.dirname(os.path.dirname(HERE))
ADB = os.path.join(os.environ.get("ANDROID_HOME") or os.path.expanduser("~/Android/Sdk"), "platform-tools", "adb")
ON_DEVICE = "/data/local/tmp/papricot-pages"
PULLED = os.path.join(ROOT, "build", "corpus-pages")
KNOWN = os.path.join(HERE, "pages-known-differences.tsv")
MIN_FILES = 3000
WORKERS = 8
DPI = 72
# Pages of each file that are drawn: enough to see every edit, as only the first ones change.
MAX_DRAWN = 3
# Poppler draws a page alike wherever it is, so two drawings differ where any pixel does by more than this many gray levels.
CHANGED = 16
# The identifier of a saved file, written in hexadecimal or as text.
SAVED_ID = re.compile(rb"/ID\s*\[\s*<[0-9A-Fa-f]*>\s*(?:<[0-9A-Fa-f]*>|\((?:\\.|[^\\)])*\))\s*\]", re.DOTALL)
# A file with text on its pages, whose self-test copies are damaged in ways the check must find.
SELF_TEST = "qpdf/qpdf/11-pages.pdf"


def devices():
    out = subprocess.run([ADB, "devices"], stdout=subprocess.PIPE, text=True, check=True).stdout
    return [line.split()[0] for line in out.splitlines()[1:] if line.strip().endswith("\tdevice")]


def pull(serial):
    """Pulls the device's saved files; returns the folder they are in, or None if the device has none."""
    target = os.path.join(PULLED, serial)
    shutil.rmtree(target, ignore_errors=True)
    os.makedirs(os.path.dirname(target), exist_ok=True)
    result = subprocess.run([ADB, "-s", serial, "pull", ON_DEVICE, target], stdout=subprocess.DEVNULL,
                            stderr=subprocess.PIPE, text=True)
    return target if result.returncode == 0 and os.path.isdir(target) else None


def draw(path, page, work, name):
    """Poppler's gray image of [page], from 0, of [path]; None if it draws none."""
    target = os.path.join(work, name)
    run("pdftoppm", "-r", str(DPI), "-gray", "-f", str(page + 1), "-l", str(page + 1), "-singlefile", path, target)
    return target + ".pgm" if os.path.exists(target + ".pgm") else None


def differs(image_a, image_b):
    with Image.open(image_a) as a, Image.open(image_b) as b:
        return a.size != b.size or ImageChops.difference(a.convert("L"), b.convert("L")).getextrema()[1] > CHANGED


def problem_of(original, written, described):
    """What is wrong with [written], whose pages are those of [original] that [described] says, or None."""
    problems, _ = no_worse(original, written, annotated=True, pages=described["pages"])
    if problems:
        return problems[0]
    work = tempfile.mkdtemp(prefix="pages-")
    try:
        for place, origin in enumerate(described["origins"][:MAX_DRAWN]):
            if origin < 0:
                continue
            before = draw(original, origin, work, f"before-{place}")
            after = draw(written, place, work, f"after-{place}")
            if before is None:
                continue
            if after is None:
                return f"page {place + 1} is not drawn"
            if place == 0:
                with Image.open(before) as a, Image.open(after) as b:
                    if a.size != (b.height, b.width):
                        return f"page 1 is {b.size}, not {a.size} turned"
                continue
            if differs(before, after):
                return f"page {place + 1}, page {origin + 1} before, is drawn differently"
        return None
    finally:
        shutil.rmtree(work)


def check(job):
    relative, original, written = job
    with open(written[:-len(".pdf")] + ".json", encoding="utf-8") as described:
        described = json.load(described)
    try:
        return relative, problem_of(original, written, described)
    except subprocess.TimeoutExpired:
        return relative, "a validator timed out"


def self_test(folder):
    """The planted faults that are not found: two pages swapped, one not turned, one missing."""
    original, written = os.path.join(corpus_dir(), SELF_TEST), os.path.join(folder, SELF_TEST)
    with open(written[:-len(".pdf")] + ".json", encoding="utf-8") as described:
        described = json.load(described)
    count = described["pages"]
    faults = {
        "swapped pages": ["--pages", ".", "1,3,2,4-z", "--"],
        "a page not turned": ["--rotate=-90:1"],
        "a missing page": ["--pages", ".", f"1-{count - 1}", "--"],
    }
    missed = []
    work = tempfile.mkdtemp(prefix="pages-self-test-")
    try:
        for name, arguments in faults.items():
            damaged = os.path.join(work, "damaged.pdf")
            subprocess.run(["qpdf", written, *arguments, damaged], check=True)
            if problem_of(original, damaged, described) is None:
                missed.append(name)
    finally:
        shutil.rmtree(work)
    return missed


def known_differences():
    known = {}
    with open(KNOWN, encoding="utf-8") as lines:
        for line in lines:
            line = line.rstrip("\n")
            if not line.strip() or line.startswith("#"):
                continue
            path, problem, _ = line.split("\t")
            known[path] = problem
    return known


def main():
    serials = devices()
    if not serials:
        print("No device or emulator connected.", file=sys.stderr)
        return 1
    corpus = corpus_dir()
    jobs, seen = [], set()
    for serial in serials:
        folder = pull(serial)
        found = sorted(os.path.relpath(os.path.join(directory, name), folder)
                       for directory, _, names in os.walk(folder or "") for name in names if name.endswith(".pdf"))
        if len(found) < MIN_FILES:
            print(f"FAIL  {serial} has {len(found)} files with changed pages, expected at least {MIN_FILES}; "
                  "CorpusPagesTest must run first")
            return 1
        for relative in found:
            path = os.path.join(folder, relative)
            # Devices mostly write the same file, but for the identifier each gets when it is saved.
            with open(path, "rb") as file:
                content = hashlib.sha256(SAVED_ID.sub(b"", file.read())).digest()
            if (relative, content) not in seen:
                seen.add((relative, content))
                jobs.append((relative, os.path.join(corpus, relative), path))
        print(f"OK    {len(found)} files from {serial}")
    failed = False
    for fault in self_test(os.path.join(PULLED, serials[0])):
        failed = True
        print(f"FAIL  self-test: {fault} not found")
    with ProcessPoolExecutor(max_workers=WORKERS) as pool:
        problems = {relative: problem for relative, problem in pool.map(check, jobs, chunksize=8) if problem}
    known = known_differences()
    for path in sorted(problems.keys() | known.keys()):
        if problems.get(path) != known.get(path):
            failed = True
            print(f"{'NEW  ' if path in problems else 'STALE'} {path}\t{problems.get(path) or known[path] + ' (now passes)'}")
    if not failed:
        print(f"OK    {len(jobs)} files with changed pages, {len(known)} known differences")
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main())
