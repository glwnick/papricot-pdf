#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 The Papricot Authors
# SPDX-License-Identifier: AGPL-3.0-or-later
"""Checks the pages CorpusForeignPagesTest copied from corpus files on each connected device
(docs/adr/0067-copying-pages-between-documents.md).

The test writes the last, first and middle page of every corpus file as a file of their own in /data/local/tmp/papricot-copied,
under its path in the corpus, and in the folder "inserted" the document it put them into: NAME.pdf, with NAME.json saying
which page of the original each page is, or -1 for the document's own. This script pulls them and checks each: qpdf finds it no
worse than the original, with the pages it should have, and Poppler draws the copies as it draws the pages in the original.
For one file in SAMPLE, Ghostscript, PDFium and pdf.js must do so too.

Explained failures are in copied-known-differences.tsv (path, problem, reason); any other fails the check, and so does a
listed one that no longer happens.

Usage: check-copied.py   (devices from `adb devices`; run after the device tests)
"""

import os
import shutil
import subprocess
import sys
import tempfile
import zlib

# Importing a sibling script must not leave a bytecode cache in the source tree.
sys.dont_write_bytecode = True
HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import page_files  # noqa: E402
from fetch import corpus_dir  # noqa: E402
from roundtrip import render  # noqa: E402

ON_DEVICE = "/data/local/tmp/papricot-copied"
PULLED = os.path.join(page_files.ROOT, "build", "corpus-copied")
KNOWN = os.path.join(HERE, "copied-known-differences.tsv")
INSERTED = "inserted" + os.sep
# The document the pages were put into.
OTHER = "other.pdf"
MIN_FILES = 6000
# A file with text on its pages, whose self-test copies are damaged in ways the check must find.
SELF_TEST = "qpdf/qpdf/11-pages.pdf"


# Every how many files, chosen by their path, the readers other than Poppler draw too, as they take much longer.
SAMPLE = 20
OTHER_READERS = ("ghostscript", "pdfium", "pdfjs")


def drawn_otherwise(original, written, origins):
    """The reader, of OTHER_READERS, that draws a page of [written] otherwise than the one of [original] it is, or None. The
    original's pages are put in the same order with qpdf first, as a reader draws the first pages of a file."""
    kept = [(place, origin) for place, origin in enumerate(origins) if origin >= 0]
    work = tempfile.mkdtemp(prefix="copied-")
    try:
        chosen = os.path.join(work, "original.pdf")
        subprocess.run(["qpdf", "--warning-exit-0", original, "--pages", ".", ",".join(str(origin + 1) for _, origin in kept),
                        "--", chosen], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, timeout=60)
        if not os.path.exists(chosen):
            return None
        for reader in OTHER_READERS:
            before = render(reader, chosen, len(kept), os.path.join(work, reader + "-before"))
            after = render(reader, written, kept[-1][0] + 1, os.path.join(work, reader + "-after"))
            # A reader that does not draw every page of the original has nothing to compare.
            if len(before) != len(kept):
                continue
            if len(after) != kept[-1][0] + 1:
                return f"{reader} draws {len(after)} pages, not {kept[-1][0] + 1}"
            for (place, origin), image in zip(kept, before):
                if page_files.differs(image, after[place]):
                    return f"{reader} draws page {place + 1}, page {origin + 1} before, differently"
        return None
    finally:
        shutil.rmtree(work)


def original_of(path):
    return None if path == OTHER else path.removeprefix(INSERTED)


def check(job):
    relative, original, written = job
    try:
        description = page_files.described(written)
        problem = page_files.problem_of(original, written, description)
        if problem is None and (relative == SELF_TEST or zlib.crc32(relative.encode()) % SAMPLE == 0):
            problem = drawn_otherwise(original, written, description["origins"])
        return relative, problem
    except subprocess.TimeoutExpired:
        return relative, "a validator timed out"


def self_test(folder):
    """The planted faults that are not found, in both files: two pages swapped, one turned, one missing."""
    missed = []
    for start, first in ((INSERTED, 4), ("", 1)):
        written = os.path.join(folder, start + SELF_TEST)
        count = page_files.described(written)["pages"]
        order = [str(page) for page in range(1, count + 1)]
        order[first - 1], order[first] = order[first], order[first - 1]
        missed += page_files.missed_faults(os.path.join(corpus_dir(), SELF_TEST), written, {
            f"{start}swapped pages": ["--pages", ".", ",".join(order), "--"],
            f"{start}a turned page": [f"--rotate=+90:{first}"],
            f"{start}a missing page": ["--pages", ".", f"1-{count - 1}", "--"],
        })
    missed += readers_missing_a_fault(os.path.join(corpus_dir(), SELF_TEST), os.path.join(folder, SELF_TEST))
    return missed


def readers_missing_a_fault(original, written):
    """Whether a page turned upside down in [written] goes unnoticed by the other readers, or a file as it is does not pass."""
    origins = page_files.described(written)["origins"]
    with tempfile.TemporaryDirectory(prefix="copied-self-test-") as work:
        turned = os.path.join(work, "turned.pdf")
        subprocess.run(["qpdf", written, "--rotate=+180:1", turned], check=True)
        found = drawn_otherwise(original, turned, origins)
    return [] if found and drawn_otherwise(original, written, origins) is None else ["a page upside down in the other readers"]


def main():
    serials = page_files.devices()
    if not serials:
        print("No device or emulator connected.", file=sys.stderr)
        return 1
    jobs = page_files.jobs_of(serials, ON_DEVICE, PULLED, original_of, MIN_FILES, "CorpusForeignPagesTest")
    if jobs is None:
        return 1
    failed = False
    for fault in self_test(os.path.join(PULLED, serials[0])):
        failed = True
        print(f"FAIL  self-test: {fault} not found")
    known = page_files.known_differences(KNOWN)
    failed = page_files.unexplained(page_files.problems_of(jobs, check), known) or failed
    if not failed:
        print(f"OK    {len(jobs)} files with copied pages, {len(known)} known differences")
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main())
