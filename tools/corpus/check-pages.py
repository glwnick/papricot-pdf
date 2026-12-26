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

import os
import subprocess
import sys

# Importing a sibling script must not leave a bytecode cache in the source tree.
sys.dont_write_bytecode = True
HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import page_files  # noqa: E402
from fetch import corpus_dir  # noqa: E402

ON_DEVICE = "/data/local/tmp/papricot-pages"
PULLED = os.path.join(page_files.ROOT, "build", "corpus-pages")
KNOWN = os.path.join(HERE, "pages-known-differences.tsv")
MIN_FILES = 3000
# A file with text on its pages, whose self-test copies are damaged in ways the check must find.
SELF_TEST = "qpdf/qpdf/11-pages.pdf"


def is_turned(place):
    """The test turns the page it moves to the front."""
    return place == 0


def check(job):
    relative, original, written = job
    try:
        return relative, page_files.problem_of(original, written, page_files.described(written), is_turned)
    except subprocess.TimeoutExpired:
        return relative, "a validator timed out"


def self_test(folder):
    """The planted faults that are not found: two pages swapped, one not turned, one missing."""
    written = os.path.join(folder, SELF_TEST)
    count = page_files.described(written)["pages"]
    return page_files.missed_faults(os.path.join(corpus_dir(), SELF_TEST), written, {
        "swapped pages": ["--pages", ".", "1,3,2,4-z", "--"],
        "a page not turned": ["--rotate=-90:1"],
        "a missing page": ["--pages", ".", f"1-{count - 1}", "--"],
    }, is_turned)


def main():
    serials = page_files.devices()
    if not serials:
        print("No device or emulator connected.", file=sys.stderr)
        return 1
    jobs = page_files.jobs_of(serials, ON_DEVICE, PULLED, lambda path: path, MIN_FILES, "CorpusPagesTest")
    if jobs is None:
        return 1
    failed = False
    for fault in self_test(os.path.join(PULLED, serials[0])):
        failed = True
        print(f"FAIL  self-test: {fault} not found")
    known = page_files.known_differences(KNOWN)
    failed = page_files.unexplained(page_files.problems_of(jobs, check), known) or failed
    if not failed:
        print(f"OK    {len(jobs)} files with changed pages, {len(known)} known differences")
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main())
