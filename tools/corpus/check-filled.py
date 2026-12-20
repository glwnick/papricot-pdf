#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 The Papricot Authors
# SPDX-License-Identifier: AGPL-3.0-or-later
"""Validates the forms FillFormEndToEndTest filled in on each connected device (docs/adr/0050-fill-mode.md).

The test fills in a real form of the corpus through the app, as a reader does, saves it, and leaves it with the values
it typed (NAME.json beside NAME.pdf, by full field name) in /data/local/tmp/papricot-filled, under its path in the
corpus. This script pulls them and checks each against its original with `roundtrip.py --filled`: no worse in qpdf,
the values in the file and as PDFium and pdf.js read them, the pages drawn as before around the filled fields in
Poppler, Ghostscript, PDFium and pdf.js, and the filled fields drawn alike in each.

Usage: check-filled.py   (devices from `adb devices`; run after the device tests)
"""

import json
import os
import shutil
import subprocess
import sys

# Importing a sibling script must not leave a bytecode cache in the source tree.
sys.dont_write_bytecode = True
HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
from fetch import corpus_dir  # noqa: E402
from roundtrip import validate_filled  # noqa: E402

ROOT = os.path.dirname(os.path.dirname(HERE))
ADB = os.path.join(os.environ.get("ANDROID_HOME") or os.path.expanduser("~/Android/Sdk"), "platform-tools", "adb")
ON_DEVICE = "/data/local/tmp/papricot-filled"
PULLED = os.path.join(ROOT, "build", "corpus-filled")


def devices():
    out = subprocess.run([ADB, "devices"], stdout=subprocess.PIPE, text=True, check=True).stdout
    return [line.split()[0] for line in out.splitlines()[1:] if line.strip().endswith("\tdevice")]


def pull(serial):
    """Pulls the device's filled forms; returns the folder they are in, or None if the device has none."""
    target = os.path.join(PULLED, serial)
    shutil.rmtree(target, ignore_errors=True)
    os.makedirs(os.path.dirname(target), exist_ok=True)
    result = subprocess.run([ADB, "-s", serial, "pull", ON_DEVICE, target], stdout=subprocess.DEVNULL,
                            stderr=subprocess.PIPE, text=True)
    return target if result.returncode == 0 and os.path.isdir(target) else None


def filled_forms(folder):
    """Each filled form in [folder]: its path in the corpus, the file, and the values it must hold."""
    for directory, _, names in os.walk(folder):
        for name in sorted(names):
            if not name.endswith(".pdf"):
                continue
            path = os.path.join(directory, name)
            with open(path[:-len(".pdf")] + ".json", encoding="utf-8") as values:
                yield os.path.relpath(path, folder), path, json.load(values)


def main():
    serials = devices()
    if not serials:
        print("No device or emulator connected.", file=sys.stderr)
        return 1
    corpus = corpus_dir()
    failed = False
    for serial in serials:
        folder = pull(serial)
        forms = list(filled_forms(folder)) if folder else []
        if not forms:
            print(f"FAIL  {serial} has no filled forms; FillFormEndToEndTest must run first")
            return 1
        for relative, written, values in forms:
            try:
                problems = validate_filled(os.path.join(corpus, relative), written, values)
            except subprocess.TimeoutExpired:
                problems = ["a validator timed out"]
            for problem in problems:
                print(f"FAIL  {serial} {relative}: {problem}")
            if problems:
                failed = True
            else:
                print(f"OK    {serial} {relative}: {len(values)} fields filled in")
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main())
