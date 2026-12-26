# SPDX-FileCopyrightText: 2026 The Papricot Authors
# SPDX-License-Identifier: AGPL-3.0-or-later
"""Checks files whose pages come from corpus files, which device tests left in a folder on each device: NAME.pdf, with
NAME.json saying which page of the original each page is. qpdf must find each no worse than its original, with the pages it
should have, and Poppler must draw its pages as it draws them in the original. Used by check-pages.py and check-copied.py.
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

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
from PIL import Image, ImageChops  # noqa: E402
from fetch import corpus_dir  # noqa: E402
from roundtrip import no_worse, run  # noqa: E402

ROOT = os.path.dirname(os.path.dirname(HERE))
ADB = os.path.join(os.environ.get("ANDROID_HOME") or os.path.expanduser("~/Android/Sdk"), "platform-tools", "adb")
WORKERS = 8
DPI = 72
# A page is up to 200 inches wide and high, drawn here in more detail than roundtrip.py allows for.
Image.MAX_IMAGE_PIXELS = (201 * DPI) ** 2
# Pages of each file that are drawn: enough to see every edit, as only the first ones change.
MAX_DRAWN = 3
# Poppler draws a page alike wherever it is, so two drawings differ where any pixel does by more than this many gray levels.
CHANGED = 16
# The identifier of a saved file, written in hexadecimal or as text.
SAVED_ID = re.compile(rb"/ID\s*\[\s*<[0-9A-Fa-f]*>\s*(?:<[0-9A-Fa-f]*>|\((?:\\.|[^\\)])*\))\s*\]", re.DOTALL)


def devices():
    out = subprocess.run([ADB, "devices"], stdout=subprocess.PIPE, text=True, check=True).stdout
    return [line.split()[0] for line in out.splitlines()[1:] if line.strip().endswith("\tdevice")]


def pull(serial, on_device, pulled):
    """Pulls the device's files into a folder of its own in [pulled]; returns that, or None if the device has none."""
    target = os.path.join(pulled, serial)
    shutil.rmtree(target, ignore_errors=True)
    os.makedirs(pulled, exist_ok=True)
    result = subprocess.run([ADB, "-s", serial, "pull", on_device, target], stdout=subprocess.DEVNULL,
                            stderr=subprocess.PIPE, text=True)
    return target if result.returncode == 0 and os.path.isdir(target) else None


def draw(path, page, work, name):
    """Poppler's gray image of [page], from 0, of [path]; None if it draws none, or gives up on it."""
    target = os.path.join(work, name)
    try:
        run("pdftoppm", "-r", str(DPI), "-gray", "-f", str(page + 1), "-l", str(page + 1), "-singlefile", path, target)
    except subprocess.TimeoutExpired:
        return None
    if not os.path.exists(target + ".pgm"):
        return None
    with Image.open(target + ".pgm") as image:
        # What it writes for a page it cannot read.
        return None if image.size == (1, 1) else target + ".pgm"


def differs(image_a, image_b):
    with Image.open(image_a) as a, Image.open(image_b) as b:
        return a.size != b.size or ImageChops.difference(a.convert("L"), b.convert("L")).getextrema()[1] > CHANGED


def described(written):
    """What the device test says of the file [written]."""
    with open(written[:-len(".pdf")] + ".json", encoding="utf-8") as description:
        return json.load(description)


def problem_of(original, written, description, is_turned=lambda place: False):
    """What is wrong with [written], whose pages are those of [original] that [description] says, or None. [is_turned] says
    which places have a page turned to the right, of which only the size is compared."""
    problems, _ = no_worse(original, written, annotated=True, pages=description["pages"])
    if problems:
        return problems[0]
    work = tempfile.mkdtemp(prefix="pages-")
    try:
        kept = [(place, origin) for place, origin in enumerate(description["origins"]) if origin >= 0]
        for place, origin in kept[:MAX_DRAWN]:
            before = draw(original, origin, work, f"before-{place}")
            after = draw(written, place, work, f"after-{place}")
            if before is None:
                continue
            if after is None:
                return f"page {place + 1} is not drawn"
            if is_turned(place):
                with Image.open(before) as a, Image.open(after) as b:
                    if a.size != (b.height, b.width):
                        return f"page {place + 1} is {b.size}, not {a.size} turned"
            elif differs(before, after):
                return f"page {place + 1}, page {origin + 1} before, is drawn differently"
        return None
    finally:
        shutil.rmtree(work)


def missed_faults(original, written, faults, is_turned=lambda place: False):
    """Those of [faults], names with qpdf's arguments that damage [written] so, which [problem_of] does not find."""
    missed = []
    work = tempfile.mkdtemp(prefix="pages-self-test-")
    try:
        for name, arguments in faults.items():
            damaged = os.path.join(work, "damaged.pdf")
            subprocess.run(["qpdf", written, *arguments, damaged], check=True)
            if problem_of(original, damaged, described(written), is_turned) is None:
                missed.append(name)
    finally:
        shutil.rmtree(work)
    return missed


def jobs_of(serials, on_device, pulled, original_of, least, test):
    """The files of every device to check, as (path, original, file), each content once; [original_of] gives the path in
    the corpus of the one a file is made from, or None for a file that is not to be checked. None, and says so, if a device
    has fewer than [least], which [test] makes."""
    corpus = corpus_dir()
    jobs, seen = [], set()
    for serial in serials:
        folder = pull(serial, on_device, pulled)
        found = sorted(os.path.relpath(os.path.join(directory, name), folder)
                       for directory, _, names in os.walk(folder or "") for name in names if name.endswith(".pdf"))
        found = [relative for relative in found if original_of(relative) is not None]
        if len(found) < least:
            print(f"FAIL  {serial} has {len(found)} files, expected at least {least}; {test} must run first")
            return None
        for relative in found:
            path = os.path.join(folder, relative)
            # Devices mostly write the same file, but for the identifier each gets when it is saved.
            with open(path, "rb") as file:
                content = hashlib.sha256(SAVED_ID.sub(b"", file.read())).digest()
            if (relative, content) not in seen:
                seen.add((relative, content))
                jobs.append((relative, os.path.join(corpus, original_of(relative)), path))
        print(f"OK    {len(found)} files from {serial}")
    return jobs


def problems_of(jobs, check):
    """The problem [check] finds in each of [jobs], by path, for those that have one."""
    with ProcessPoolExecutor(max_workers=WORKERS) as pool:
        return {relative: problem for relative, problem in pool.map(check, jobs, chunksize=8) if problem}


def known_differences(path):
    known = {}
    with open(path, encoding="utf-8") as lines:
        for line in lines:
            line = line.rstrip("\n")
            if not line.strip() or line.startswith("#"):
                continue
            name, problem, _ = line.split("\t")
            known[name] = problem
    return known


def unexplained(problems, known):
    """Prints each of [problems] that is not [known], and each known one that is gone; returns whether there are any."""
    found = False
    for path in sorted(problems.keys() | known.keys()):
        if problems.get(path) != known.get(path):
            found = True
            print(f"{'NEW  ' if path in problems else 'STALE'} {path}\t{problems.get(path) or known[path] + ' (now passes)'}")
    return found
