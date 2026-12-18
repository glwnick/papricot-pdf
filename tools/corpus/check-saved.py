#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 The Papricot Authors
# SPDX-License-Identifier: AGPL-3.0-or-later
"""Validates the files CorpusEngineTest saved on each connected device: the corpus round trip of the save pipeline
(docs/adr/0036-saving.md).

The test adds one square to page 1 of every corpus file that opens and saves it as the app does, into
/data/local/tmp/papricot-corpus-saved on the device. This script pulls those files and checks each against its
original with `roundtrip.py --annotated`: no worse in qpdf, the same pages rendering the same in Poppler, Ghostscript,
PDFium and pdf.js, every annotation of the original unchanged, and exactly one annotation more. Files that are byte for byte the same on several devices are checked once.

Explained failures are listed in roundtrip-known-differences.tsv (path, problem, reason); any other failure fails the
check, and so does a listed one that no longer happens, so the list stays true.

Usage: check-saved.py   (devices from `adb devices`; run after the device tests)
"""

import hashlib
import os
import shutil
import subprocess
import sys
from concurrent.futures import ProcessPoolExecutor

# Importing a sibling script must not leave a bytecode cache in the source tree.
sys.dont_write_bytecode = True
HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
from fetch import corpus_dir  # noqa: E402
from roundtrip import validate  # noqa: E402

ROOT = os.path.dirname(os.path.dirname(HERE))
ADB = os.path.join(os.environ.get("ANDROID_HOME") or os.path.expanduser("~/Android/Sdk"), "platform-tools", "adb")
ON_DEVICE = "/data/local/tmp/papricot-corpus-saved"
PULLED = os.path.join(ROOT, "build", "corpus-saved")
KNOWN = os.path.join(HERE, "roundtrip-known-differences.tsv")
WORKERS = 8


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


def saved_files(folder):
    for directory, _, names in os.walk(folder):
        for name in names:
            path = os.path.join(directory, name)
            yield os.path.relpath(path, folder), path


def digest(path):
    with open(path, "rb") as f:
        return hashlib.sha256(f.read()).hexdigest()


def check(pair):
    relative, original, written = pair
    try:
        problems = validate(original, written, annotated=True)
    except subprocess.TimeoutExpired:
        problems = ["a validator timed out"]
    return relative, problems[0] if problems else None


def known_differences():
    known = {}
    with open(KNOWN) as f:
        for line in f:
            line = line.rstrip("\n")
            if not line.strip() or line.startswith("#"):
                continue
            fields = line.split("\t")
            if len(fields) != 3:
                raise SystemExit(f"Known difference needs path, problem and reason: {line}")
            known[fields[0]] = fields[1]
    return known


def main():
    serials = devices()
    if not serials:
        print("No device or emulator connected.", file=sys.stderr)
        return 1
    corpus = corpus_dir()
    pairs, seen = [], set()
    for serial in serials:
        folder = pull(serial)
        if folder is None:
            print(f"FAIL  {serial} has no saved corpus files; CorpusEngineTest must run first")
            return 1
        count = 0
        for relative, written in saved_files(folder):
            count += 1
            key = (relative, digest(written))
            if key in seen:
                continue
            seen.add(key)
            pairs.append((relative, os.path.join(corpus, relative), written))
        print(f"OK    {count} saved files from {serial}")
    found = {}
    with ProcessPoolExecutor(max_workers=WORKERS) as pool:
        for relative, problem in pool.map(check, pairs, chunksize=4):
            if problem:
                found[relative] = problem
    known = known_differences()
    unexpected = {p: problem for p, problem in found.items() if known.get(p) != problem}
    stale = {p: problem for p, problem in known.items() if found.get(p) != problem}
    for path, problem in sorted(unexpected.items()):
        print(f"NEW    {path}\t{problem}")
    for path, problem in sorted(stale.items()):
        print(f"STALE  {path}\t{problem} (now: {found.get(path, 'passes')})")
    if unexpected or stale:
        print(f"FAIL  {len(unexpected)} unexpected and {len(stale)} stale differences in {len(pairs)} saved files")
        return 1
    print(f"OK    {len(pairs)} saved files validated, {len(known)} known differences")
    return 0


if __name__ == "__main__":
    sys.exit(main())
