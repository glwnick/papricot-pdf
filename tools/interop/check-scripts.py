#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 The Papricot Authors
# SPDX-License-Identifier: AGPL-3.0-or-later
"""Checks that forms calculate in the app as in pdf.js, as Firefox runs their scripts (docs/adr/0053-form-scripts.md).

CorpusFormScriptsTest fills in the corpus forms that calculate, with their scripts on, and leaves what it filled in and
what the text fields and combo boxes hold then in /data/local/tmp/papricot-scripts on each device, as NAME.json. This script pulls them,
fills in the same values in the same order in pdf.js, and compares every field. Dates are compared as the days they
name, since pdf.js holds one as a moment in time.

Usage: check-scripts.py   (devices from `adb devices`; run after the device tests)
"""

import datetime
import json
import os
import shutil
import subprocess
import sys

# Importing a sibling script must not leave a bytecode cache in the source tree.
sys.dont_write_bytecode = True
HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(os.path.dirname(HERE))
sys.path.insert(0, os.path.join(ROOT, "tools", "corpus"))
from fetch import corpus_dir  # noqa: E402

ADB = os.path.join(os.environ.get("ANDROID_HOME") or os.path.expanduser("~/Android/Sdk"), "platform-tools", "adb")
PDFJS = os.path.join(os.environ.get("PAPRICOT_INTEROP") or os.path.expanduser("~/papricot-interop"), "pdfjs")
ON_DEVICE = "/data/local/tmp/papricot-scripts"
PULLED = os.path.join(ROOT, "build", "interop-scripts")
# Every form CorpusFormScriptsTest records: a run that wrote fewer has failed.
FORMS = {"esc-sf1012-travel-voucher.json", "doi-ibc-pcs-200-worksheet.json"}
DATE_FORMATS = ("%m/%d/%Y", "%m/%d/%y")
TIMEOUT_SECONDS = 60
# Two sums differ by less than this only in how their fractions were rounded.
SAME_NUMBER = 1e-6


def devices():
    out = subprocess.run([ADB, "devices"], stdout=subprocess.PIPE, text=True, check=True).stdout
    return [line.split()[0] for line in out.splitlines()[1:] if line.strip().endswith("\tdevice")]


def pull(serial):
    """Pulls the device's results; returns the folder they are in, or None if the device has none."""
    target = os.path.join(PULLED, serial)
    shutil.rmtree(target, ignore_errors=True)
    os.makedirs(os.path.dirname(target), exist_ok=True)
    result = subprocess.run([ADB, "-s", serial, "pull", ON_DEVICE, target], stdout=subprocess.DEVNULL,
                            stderr=subprocess.PIPE, text=True)
    return target if result.returncode == 0 and os.path.isdir(target) else None


def number(value):
    try:
        return float(value)
    except (TypeError, ValueError):
        return None


def day_of(value):
    """The day the text [value] names, or None if it is no date."""
    for form in DATE_FORMATS:
        try:
            return datetime.datetime.strptime(value, form).date()
        except (TypeError, ValueError):
            continue
    return None


def same(ours, theirs):
    """Whether the app's value [ours] and pdf.js's [theirs] are the same value."""
    if str(ours) == str(theirs):
        return True
    day = day_of(ours)
    if day is not None and isinstance(theirs, (int, float)):
        there = datetime.datetime.fromtimestamp(theirs / 1000).date()
        # A year of two digits: pdf.js reads each as of this century, the app keeps it as it was written.
        return (there.month, there.day, there.year % 100) == (day.month, day.day, day.year % 100)
    first, second = number(ours), number(theirs)
    return first is not None and second is not None and abs(first - second) < SAME_NUMBER


def in_pdfjs(form, steps):
    """What the fields of [form] hold once pdf.js has filled in [steps], or None with the problem printed."""
    result = subprocess.run(["node", os.path.join(HERE, "scripts-pdfjs.mjs"), PDFJS, form, steps], text=True,
                            stdout=subprocess.PIPE, stderr=subprocess.PIPE, timeout=TIMEOUT_SECONDS)
    if result.returncode != 0:
        print(f"  pdf.js failed: {result.stderr.strip()[:500]}")
        return None
    return json.loads(result.stdout)


def problems_in(path):
    """How the results in [path] differ from pdf.js's, one line each."""
    with open(path, encoding="utf-8") as file:
        ours = json.load(file)
    theirs = in_pdfjs(os.path.join(corpus_dir(), ours["path"]), path)
    if theirs is None:
        return ["pdf.js could not fill it in"]
    if len(theirs) < len(ours["steps"]):
        return [f"pdf.js set {len(theirs)} fields for {len(ours['steps'])} filled in"]
    found = []
    for name, value in theirs.items():
        if name not in ours["values"]:
            found.append(f"{name}: not read in the app")
        elif not same(ours["values"][name], value):
            found.append(f"{name}: {ours['values'][name]!r} in the app, {value!r} in pdf.js")
    print(f"  {ours['path']}: {len(theirs)} fields compared, {len(ours['steps'])} filled in, {len(found)} differ")
    return found


def main():
    serials = devices()
    if not serials:
        sys.exit("No device is connected")
    failed = False
    for serial in serials:
        print(f"{serial}:")
        folder = pull(serial)
        names = set(os.listdir(folder)) if folder else set()
        if names != FORMS:
            print(f"  expected {sorted(FORMS)}, found {sorted(names)}: run CorpusFormScriptsTest first")
            failed = True
            continue
        for name in sorted(names):
            for problem in problems_in(os.path.join(folder, name)):
                print(f"  {name}: {problem}")
                failed = True
    sys.exit(1 if failed else 0)


if __name__ == "__main__":
    main()
