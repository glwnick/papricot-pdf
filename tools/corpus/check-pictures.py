#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 The Papricot Authors
# SPDX-License-Identifier: AGPL-3.0-or-later
"""Checks the pictures SavePicturesEndToEndTest saved and shared through the app on each connected device
(docs/adr/0072-pdf-to-pictures.md): each has the size, the resolution and the look of its page as Poppler draws it.

Usage: check-pictures.py   (devices from `adb devices`; run after the device tests)
"""

import os
import re
import subprocess
import sys
import tempfile

from PIL import Image, ImageChops, ImageFilter

ADB = os.path.join(os.environ.get("ANDROID_HOME") or os.path.expanduser("~/Android/Sdk"), "platform-tools", "adb")
ON_DEVICE = "/data/local/tmp/papricot-page-pictures"
DOCUMENT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "../../core/testing/src/main/assets/papricot-fixtures/pages.pdf")
DPI = 150

# The pages, from 1, each folder has pictures of, and in which format.
EXPECTED = {"saved": ("PNG", {1, 3, 5}), "shared": ("JPEG", {2, 6})}

# Readers place letters up to a pixel apart and smooth them each in their own way, so both pictures are blurred before they are
# compared: the most any pixel then differs, of 255 levels, stays below 70, the most of it where each
# draws its own icon for a note, while another page, or one turned, differs by all of them.
BLUR = 4
MAX_DIFFERENCE = 100


def run(*command):
    return subprocess.run(command, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, timeout=120)


def problem_of(picture, page, kind, folder):
    drawn = os.path.join(folder, f"poppler-{page}")
    if not os.path.exists(drawn + ".png"):
        run("pdftoppm", "-r", str(DPI), "-f", str(page), "-l", str(page), "-cropbox", "-png", "-singlefile", DOCUMENT, drawn)
    # As viewers do, the crop box is what there is of a page.
    with Image.open(picture) as ours, Image.open(drawn + ".png") as theirs:
        if ours.format != kind:
            return f"it is a {ours.format}"
        if any(abs(one - other) > 1 for one, other in zip(ours.size, theirs.size)):
            return f"it has {ours.size} pixels, not {theirs.size}"
        if any(abs(dpi - DPI) > 0.1 for dpi in ours.info["dpi"]):
            return f"it says it has {ours.info['dpi']} dpi"
        size = (min(ours.width, theirs.width), min(ours.height, theirs.height))
        pair = [image.convert("RGB").crop((0, 0, *size)).filter(ImageFilter.GaussianBlur(BLUR)) for image in (ours, theirs)]
        far = max(high for _, high in ImageChops.difference(*pair).getextrema())
        return f"it differs from Poppler's drawing by {far} levels" if far > MAX_DIFFERENCE else None


def problems_on(serial, folder):
    if run(ADB, "-s", serial, "pull", ON_DEVICE, folder).returncode != 0:
        return ["it left no pictures"]
    problems = []
    for name, (kind, pages) in EXPECTED.items():
        there = os.path.join(folder, os.path.basename(ON_DEVICE), name)
        if not os.path.isdir(there):
            problems.append(f"nothing was {name}")
            continue
        pictures = {int(re.search(r" - (\d+)\.", file)[1]): os.path.join(there, file) for file in os.listdir(there)}
        if set(pictures) != pages:
            problems.append(f"{name} has pages {sorted(pictures)}, not {sorted(pages)}")
        for page, picture in sorted(pictures.items()):
            problem = problem_of(picture, page, kind, folder)
            if problem:
                problems.append(f"{name}, page {page}: {problem}")
    return problems


def main():
    listed = run(ADB, "devices").stdout.splitlines()[1:]
    serials = [line.split()[0] for line in listed if line.endswith("\tdevice")]
    if not serials:
        sys.exit("FAIL: no device is connected")
    failed = False
    for serial in serials:
        with tempfile.TemporaryDirectory() as folder:
            problems = problems_on(serial, folder)
        failed |= bool(problems)
        print(f"{'FAIL' if problems else 'OK  '}  {serial}: {'; '.join(problems) or 'every picture looks like its page'}")
    sys.exit(1 if failed else 0)


if __name__ == "__main__":
    main()
