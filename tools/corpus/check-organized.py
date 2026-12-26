#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 The Papricot Authors
# SPDX-License-Identifier: AGPL-3.0-or-later
"""Checks the file OrganizePagesEndToEndTest organized through the app on each connected device
(docs/adr/0066-organizing-pages.md): qpdf finds nothing wrong with it, and Poppler finds each page where the test put it,
turned as it left it. And the file InsertPagesEndToEndTest put pages into (docs/adr/0068-inserting-pages.md): Poppler,
Ghostscript, PDFium and pdf.js draw a blue picture and an empty page where the test put them, and the others with something.
The same for the file MergeFilesEndToEndTest merged (docs/adr/0070-merging.md), whose outline has the name of each file it is made
of. And the files SplitDocumentEndToEndTest had written
(docs/adr/0069-extracting-and-splitting.md): each has its pages of the document and nothing of the others.

Usage: check-organized.py   (devices from `adb devices`; run after the device tests)
"""

import json
import os
import re
import subprocess
import sys
import tempfile

from PIL import Image

# Importing a sibling script must not leave a bytecode cache in the source tree.
sys.dont_write_bytecode = True
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from roundtrip import render  # noqa: E402

ADB = os.path.join(os.environ.get("ANDROID_HOME") or os.path.expanduser("~/Android/Sdk"), "platform-tools", "adb")
ON_DEVICE = "/data/local/tmp/papricot-organized/organized.pdf"

# What each page of the fixture says, and how it is turned: the fifth and sixth are turned in the fixture already.
EXPECTED = [("Page two", 0), ("Page three", 0), ("Page one", 0), ("Page five", 90), ("Page six", 90), ("Page seven", 90)]

INSERTED = "/data/local/tmp/papricot-inserted/inserted.pdf"
READERS = ("poppler", "ghostscript", "pdfium", "pdfjs")

# What the document the pages were put into says after its first page: an empty page, a picture, and the two pages of the PDF.
EXPECTED_INSERTED = ["Page one", "", "", "Papricot smoke test", "Page two", "Page two", "Page three", "Page four", "Page five",
                     "Page six", "Page seven"]
BLANK, PICTURE = 1, 2

MERGED = "/data/local/tmp/papricot-merged/merged.pdf"
# A document of two pages, one of seven, and a picture.
EXPECTED_MERGED = ["Papricot smoke test", "Page two", "Page one", "Page two", "Page three", "Page four", "Page five", "Page six",
                   "Page seven", ""]
MERGED_TITLES = ["protected", "pages", "blue"]

SPLIT = "/data/local/tmp/papricot-split"
WORDS = ["Page one", "Page two", "Page three", "Page four", "Page five", "Page six", "Page seven"]
# Which pages of the fixture, from 1, each file has; the names begin with the document's, which is another in every run.
EXPECTED_SPLIT = {"parts": {" - 1-3.pdf": (1, 2, 3), " - 4-6.pdf": (4, 5, 6), " - 7.pdf": (7,), " - 2.pdf": (2,), " - 5-7.pdf": (5, 6, 7)},
                  "": {"extracted.pdf": (1, 3)}}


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


def shown(image):
    """What a page shows: "blue" where only a picture that fills it is, "nothing" if it is all white, or else "something"."""
    with Image.open(image) as page:
        colors = page.convert("RGB")
        red, green, blue = colors.getpixel((colors.width * 3 // 4, colors.height * 3 // 4))
        if blue > 200 and red < 60 and green < 60:
            return "blue"
        return "nothing" if all(low > 250 for low, _ in colors.getextrema()) else "something"


def problem_of_inserted(path):
    return problem_of_pages(path, EXPECTED_INSERTED, {BLANK: "nothing", PICTURE: "blue"})


def problem_of_merged(path):
    problem = problem_of_pages(path, EXPECTED_MERGED, {len(EXPECTED_MERGED) - 1: "blue"})
    outline = json.loads(run("qpdf", "--json", "--json-key=outlines", path).stdout).get("outlines", [])
    titles = [entry["title"] for entry in outline]
    return problem or (None if titles == MERGED_TITLES else f"the outline has {titles}, not {MERGED_TITLES}")


def problem_of_pages(path, words, shows):
    """What is wrong with a file whose pages should say [words], or None; [shows] what those that say nothing show, by place."""
    checked = run("qpdf", "--check", path)
    if checked.returncode != 0:
        return "qpdf: " + checked.stdout.strip().replace("\n", "; ")
    said = [text for text, _ in pages_of(path)]
    if said != words:
        return f"the pages say {said}, not {words}"
    expected = [shows.get(place, "something") for place in range(len(said))]
    with tempfile.TemporaryDirectory(prefix="inserted-") as folder:
        for reader in READERS:
            found = [shown(image) for image in render(reader, path, len(said), os.path.join(folder, reader), color=True)]
            if found != expected:
                return f"{reader} shows {found}, not {expected}"
    return None


def problem_of_pictures(path):
    """What is wrong with a file of two blue pictures of 300 by 400 pixels that fill their pages, or None."""
    problem = problem_of_pages(path, ["", ""], {0: "blue", 1: "blue"})
    sizes = re.findall(r"size: +([\d.]+) x ([\d.]+)", run("pdfinfo", "-l", "-1", path).stdout)
    if problem is None and (len(sizes) != 2 or any(abs(float(width) / float(height) - 0.75) > 0.001 for width, height in sizes)):
        problem = f"the pages are {sizes}, not of the shape of the pictures"
    return problem


def problem_of_part(path, pages):
    """What is wrong with a file that should have these [pages] of the fixture, or None."""
    checked = run("qpdf", "--check", path)
    if checked.returncode != 0:
        return "qpdf: " + checked.stdout.strip().replace("\n", "; ")
    said = [text for text, _ in pages_of(path)]
    expected = [WORDS[page - 1] for page in pages]
    if said != expected:
        return f"the pages say {said}, not {expected}"
    content = subprocess.run(["qpdf", "--qdf", "--object-streams=disable", path, "-"], stdout=subprocess.PIPE, check=True).stdout
    # The words of a page stand in its content as they are.
    left = [word for word in WORDS if word not in expected and word.encode() in content]
    if any(word.encode() not in content for word in expected):
        return "the words of its own pages are not found, so those of others would not be"
    return f"it still holds {left}" if left else None


def problem_of_split(serial, folder):
    """What is wrong with the files the test had written, or None."""
    pulled = os.path.join(folder, f"{serial}-split")
    if run(ADB, "-s", serial, "pull", SPLIT, pulled).returncode != 0:
        return "it left no files"
    for place, files in EXPECTED_SPLIT.items():
        here = os.path.join(pulled, place)
        names = [name for name in os.listdir(here) if name.endswith(".pdf")] if os.path.isdir(here) else []
        if len(names) != len(files):
            return f"{place or 'the folder'} has {names}"
        for end, pages in files.items():
            path = next((os.path.join(pulled, place, name) for name in names if name.endswith(end)), None)
            problem = f"no file{end}" if path is None else problem_of_part(path, pages)
            if problem is not None:
                return f"{place} {end}: {problem}"
    return None


def checked_file(serial, folder, on_device, problem_in, test):
    """What is wrong with the file [test] left [on_device], or None. The check itself must see a page in the wrong place."""
    path = os.path.join(folder, f"{serial}-{os.path.basename(on_device)}")
    if run(ADB, "-s", serial, "pull", on_device, path).returncode != 0:
        return f"{test} left no file"
    problem = problem_in(path)
    if problem is None:
        swapped = os.path.join(folder, "swapped.pdf")
        subprocess.run(["qpdf", path, "--pages", ".", "1,3,2,4-z", "--", swapped], check=True)
        problem = None if problem_in(swapped) else "two swapped pages are not noticed"
    return problem


def main():
    listed = run(ADB, "devices").stdout
    devices = [line.split()[0] for line in listed.splitlines()[1:] if line.strip().endswith("\tdevice")]
    if not devices:
        sys.exit("FAIL  no device is connected")
    failed = False
    with tempfile.TemporaryDirectory(prefix="organized-") as folder:
        for serial in devices:
            for on_device, problem_in, test in FILES:
                problem = checked_file(serial, folder, on_device, problem_in, test)
                print(f"{'OK  ' if problem is None else 'FAIL'}  {serial}: {test}: {problem or 'every page is where it was put'}")
                failed |= problem is not None
            pictures = os.path.join(folder, f"{serial}-pictures.pdf")
            pulled = run(ADB, "-s", serial, "pull", PICTURES, pictures).returncode == 0
            problem = problem_of_pictures(pictures) if pulled else "it left no file"
            print(f"{'OK  ' if problem is None else 'FAIL'}  {serial}: MergeFilesEndToEndTest: {problem or 'the pictures fill their pages'}")
            failed |= problem is not None
            problem = problem_of_split(serial, folder)
            print(f"{'OK  ' if problem is None else 'FAIL'}  {serial}: SplitDocumentEndToEndTest: "
                  f"{problem or 'every file has its pages and nothing of the others'}")
            failed |= problem is not None
    sys.exit(1 if failed else 0)


FILES = ((ON_DEVICE, problem_of, "OrganizePagesEndToEndTest"), (INSERTED, problem_of_inserted, "InsertPagesEndToEndTest"),
         (MERGED, problem_of_merged, "MergeFilesEndToEndTest"))
PICTURES = "/data/local/tmp/papricot-pictures/pictures.pdf"

if __name__ == "__main__":
    main()
