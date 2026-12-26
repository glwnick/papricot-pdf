#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 The Papricot Authors
# SPDX-License-Identifier: AGPL-3.0-or-later
"""Checks the file OrganizePagesEndToEndTest organized through the app on each connected device
(docs/adr/0066-organizing-pages.md): qpdf finds nothing wrong with it, and Poppler finds each page where the test put it,
turned as it left it.

Usage: check-organized.py   (devices from `adb devices`; run after the device tests)
"""

import os
import re
import subprocess
import sys
import tempfile

ADB = os.path.join(os.environ.get("ANDROID_HOME") or os.path.expanduser("~/Android/Sdk"), "platform-tools", "adb")
ON_DEVICE = "/data/local/tmp/papricot-organized/organized.pdf"

# What each page of the fixture says, and how it is turned: the fifth and sixth are turned in the fixture already.
EXPECTED = [("Page two", 0), ("Page three", 0), ("Page one", 0), ("Page five", 90), ("Page six", 90), ("Page seven", 90)]


def run(*command):
    return subprocess.run(command, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, timeout=60)


def pages_of(path):
    """What each page says first, and how it is turned, as Poppler has it."""
    info = run("pdfinfo", "-l", "-1", path).stdout
    turned = [int(turn) for turn in re.findall(r"^Page +\d+ rot: +(\d+)", info, re.MULTILINE)]
    said = [run("pdftotext", "-f", str(page), "-l", str(page), path, "-").stdout for page in range(1, len(turned) + 1)]
    return [(text.strip().split("\n")[0], turn) for text, turn in zip(said, turned)]


def problem_of(path):
    checked = run("qpdf", "--check", path)
    if checked.returncode != 0:
        return "qpdf: " + checked.stdout.strip().replace("\n", "; ")
    found = pages_of(path)
    return None if found == EXPECTED else f"the pages are {found}, not {EXPECTED}"


def main():
    listed = run(ADB, "devices").stdout
    devices = [line.split()[0] for line in listed.splitlines()[1:] if line.strip().endswith("\tdevice")]
    if not devices:
        sys.exit("FAIL  no device is connected")
    failed = False
    with tempfile.TemporaryDirectory(prefix="organized-") as folder:
        for serial in devices:
            path = os.path.join(folder, serial + ".pdf")
            pulled = run(ADB, "-s", serial, "pull", ON_DEVICE, path)
            problem = problem_of(path) if pulled.returncode == 0 else "OrganizePagesEndToEndTest left no file"
            if problem is None:
                # The check itself must see a page in the wrong place.
                swapped = os.path.join(folder, "swapped.pdf")
                subprocess.run(["qpdf", path, "--pages", ".", "2,1,3-z", "--", swapped], check=True)
                problem = None if problem_of(swapped) else "two swapped pages are not noticed"
            print(f"{'OK  ' if problem is None else 'FAIL'}  {serial}: {problem or 'every page is where it was put'}")
            failed |= problem is not None
    sys.exit(1 if failed else 0)


if __name__ == "__main__":
    main()
