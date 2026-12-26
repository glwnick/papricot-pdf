#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 The Papricot Authors
# SPDX-License-Identifier: AGPL-3.0-or-later
"""Checks the corpus files CorpusCompressionTest made smaller on every connected device (docs/adr/0076-compressing.md): qpdf must find
each no worse than its original, Poppler must read the same text in it, and Poppler, Ghostscript, PDFium and pdf.js must
draw its first pages as they draw the original's. Explained differences are in compressed-known-differences.tsv.

Usage:
  check-compressed.py               the files on all connected devices
  check-compressed.py --self-test   a font cut too short, a missing picture and another text must be found
"""

import os
import subprocess
import sys
import tempfile
from concurrent.futures import ProcessPoolExecutor

sys.dont_write_bytecode = True
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import roundtrip  # noqa: E402
from page_files import devices, jobs_of, known_differences, unexplained  # noqa: E402

HERE = os.path.dirname(os.path.abspath(__file__))
FIXTURE = os.path.join(os.path.dirname(os.path.dirname(HERE)), "core/testing/src/main/assets/papricot-fixtures/compressing.pdf")
KNOWN = os.path.join(HERE, "compressed-known-differences.tsv")
ON_DEVICE = "/data/local/tmp/papricot-compressed"
# How far the mean of a page may be from the original's at each level, in levels of 255. Without loss, readers still may round
# the numbers of a font that was written anew in another way; with it, a page is mostly one large photo at worst.
LEVELS = {"Lossless": 0.1, "Balanced": 2.0, "Smallest": 2.0}
# Of about 670 large files each is there at one level, and of the others some.
MIN_FILES = 600
WORKERS = 6
# Enough to see each kind of picture and font, as most long files have the same on all pages.
roundtrip.MAX_PAGES = 5


def original_of(relative):
    level, _, path = relative.partition(os.sep)
    return path if level in LEVELS else None


def text_of(path):
    result = roundtrip.run("pdftotext", "-l", str(roundtrip.MAX_PAGES), path, "-")
    return result.stdout if result.returncode == 0 else None


def problem_of(original, written, level):
    problems, _ = roundtrip.no_worse(original, written, annotated=True)
    if problems:
        return problems[0]
    text = text_of(original)
    if text is not None and text_of(written) != text:
        return "Poppler reads another text"
    roundtrip.TOLERANCE = LEVELS[level]
    problems = [problem for problem in roundtrip.validate(original, written) if not problem.startswith("qpdf")]
    return problems[0] if problems else None


def check(job):
    relative, original, written = job
    try:
        return relative, problem_of(original, written, relative.partition(os.sep)[0])
    except subprocess.TimeoutExpired as late:
        return relative, f"{late.cmd[0]} takes too long"


def self_test():
    with open(FIXTURE, "rb") as file:
        whole = file.read()
    faults = {
        "a missing picture": (b"/Scan Do", b"/Scam Do"),
        "a missing font file": (b"/FontFile3 16 0 R", b"/FontFile3 99 0 R"),
        "another text": (b"(Simple text 123)", b"(Simple text 124)"),
        "a page less": (b"/Count 3", b"/Count 2"),
    }
    missed = []
    with tempfile.TemporaryDirectory() as folder:
        for name, (old, new) in faults.items():
            if whole.count(old) != 1:
                sys.exit(f"FAIL  the fixture has no {old}")
            path = os.path.join(folder, "damaged.pdf")
            with open(path, "wb") as file:
                file.write(whole.replace(old, new))
            if problem_of(FIXTURE, path, "Lossless") is None:
                missed.append(name)
        if problem_of(FIXTURE, FIXTURE, "Lossless") is not None:
            missed.append("that nothing is wrong")
    if missed:
        sys.exit(f"FAIL  not found: {', '.join(missed)}")
    print("OK    every fault is found")


def main(arguments):
    if arguments == ["--self-test"]:
        return self_test()
    if arguments:
        sys.exit(__doc__)
    serials = devices()
    if not serials:
        sys.exit("FAIL  no device is connected")
    with tempfile.TemporaryDirectory() as pulled:
        jobs = jobs_of(serials, ON_DEVICE, pulled, original_of, MIN_FILES, "CorpusCompressionTest")
        if jobs is None:
            sys.exit(1)
        with ProcessPoolExecutor(max_workers=WORKERS) as pool:
            problems = {relative: problem for relative, problem in pool.map(check, jobs) if problem}
    if unexplained(problems, known_differences(KNOWN)):
        sys.exit(1)
    print(f"OK    {len(jobs)} compressed files look and read as before in every reader")
    return None


if __name__ == "__main__":
    main(sys.argv[1:])
