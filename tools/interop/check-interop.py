#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 The Papricot Authors
# SPDX-License-Identifier: AGPL-3.0-or-later
"""Checks that other readers draw the annotations and form fields the app writes as the app draws them (docs/adr/0047-interoperability.md).

InteropFilesTest saves one file per kind of annotation and option on a blank page, and per kind of form field filled in
(field-NAME, docs/adr/0055-saving-filled-forms.md), and per tool for whole documents (document-NAME), as NAME.pdf in
/data/local/tmp/papricot-interop on each device, with MuPDF's image of its page as NAME.png. This script pulls them and
checks each file:
  - qpdf finds no problem in it;
  - Poppler, Ghostscript, PDFium (Chrome) and pdf.js (Firefox) draw page 1 as MuPDF does: the page being blank, every
    pixel that is not paper is the annotations'; each renderer's drawing lies within a pixel or two of MuPDF's, both
    ways (anti-aliasing and line widths differ by about that much: Ghostscript draws thin lines a pixel wider), and the
    two have the same color inside, where no edge blends them with the paper, or for drawings too thin to have an inside,
    in their strongest half.
  - where there is a NAME.txt, Poppler and PDFium read each of its lines in the page's text, whatever its script.

Usage: check-interop.py   (devices from `adb devices`; run after the device tests)
"""

import concurrent.futures
import json
import os
import shutil
import subprocess
import sys
import tempfile
import unicodedata

# Importing a sibling script must not leave a bytecode cache in the source tree.
sys.dont_write_bytecode = True
HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(os.path.dirname(HERE))
sys.path.insert(0, os.path.join(ROOT, "tools", "corpus"))
from PIL import Image, ImageChops, ImageFilter, ImageStat  # noqa: E402
from roundtrip import RENDERERS, render, run  # noqa: E402

ADB = os.path.join(os.environ.get("ANDROID_HOME") or os.path.expanduser("~/Android/Sdk"), "platform-tools", "adb")
ON_DEVICE = "/data/local/tmp/papricot-interop"
PULLED = os.path.join(ROOT, "build", "interop")
# InteropFilesTest's resolution.
DPI = 150
# A pixel is drawn where it is this far from white in some channel.
DRAWN = 48
# How far, in pixels, one renderer's drawing may lie from MuPDF's.
REACH = 2
# The share of one drawing within REACH of the other.
MIN_SHARED = 0.98
# How far apart, in a channel, the colors inside the two drawings may be.
COLOR_TOLERANCE = 24
# Fewest pixels inside a drawing, away from its edges, for its colors to be compared.
MIN_INSIDE = 50
# Every file InteropFilesTest writes: a run that wrote fewer has failed.
MIN_FILES = 82


def devices():
    out = subprocess.run([ADB, "devices"], stdout=subprocess.PIPE, text=True, check=True).stdout
    return [line.split()[0] for line in out.splitlines()[1:] if line.strip().endswith("\tdevice")]


def pull(serial):
    """Pulls the device's files; returns the folder they are in, or None if the device has none."""
    target = os.path.join(PULLED, serial)
    shutil.rmtree(target, ignore_errors=True)
    os.makedirs(os.path.dirname(target), exist_ok=True)
    result = subprocess.run([ADB, "-s", serial, "pull", ON_DEVICE, target], stdout=subprocess.DEVNULL,
                            stderr=subprocess.PIPE, text=True)
    return target if result.returncode == 0 and os.path.isdir(target) else None


def drawn(image):
    """The pixels of [image] that are not paper, as a mask."""
    distance = ImageChops.difference(image, Image.new("RGB", image.size, "white"))
    return max_channel(distance).point(lambda value: 255 if value > DRAWN else 0)


def max_channel(image):
    red, green, blue = image.split()
    return ImageChops.lighter(ImageChops.lighter(red, green), blue)


def count(mask):
    return mask.histogram()[255]


def shared(mask, other):
    """The share of [mask] that lies within REACH pixels of [other]."""
    near = other.filter(ImageFilter.MaxFilter(2 * REACH + 1))
    total = count(mask)
    return count(ImageChops.multiply(mask, near)) / total if total else 1.0


def color_apart(reference, image, expected, found):
    """
    How far apart, in the channel furthest apart, most pixels inside both drawings are, away from their edges (the median,
    which details drawn a pixel heavier, as Ghostscript draws thin lines, do not shift). Drawings too thin to have an
    inside (lines, ink, text marks, outlines) are compared by the color of their strongest half instead.
    """
    core = ImageChops.multiply(*(mask.filter(ImageFilter.MinFilter(2 * REACH + 1)) for mask in (expected, found)))
    if count(core) >= MIN_INSIDE:
        return ImageStat.Stat(max_channel(ImageChops.difference(reference, image)), core).median[0]
    colors = (strongest_color(reference, expected), strongest_color(image, found))
    return max(abs(a - b) for a, b in zip(*colors))


def strongest_color(image, mask):
    """
    The color of a thin drawing: the median of each channel over the half of its pixels furthest from white, where edges
    blended with the paper are left out.
    """
    distance = max_channel(ImageChops.difference(image, Image.new("RGB", image.size, "white")))
    middle = ImageStat.Stat(distance, mask).median[0]
    strong = ImageChops.multiply(mask, distance.point(lambda value: 255 if value >= middle else 0))
    return ImageStat.Stat(image, strong).median


def compare(reference, image):
    """Problems in [image], one renderer's page, against MuPDF's [reference]."""
    if abs(reference.width - image.width) > 1 or abs(reference.height - image.height) > 1:
        return [f"page is {image.size}, MuPDF's {reference.size}"]
    # Sizes may differ by a pixel, as renderers round the page's size their own ways.
    size = (min(reference.width, image.width), min(reference.height, image.height))
    reference, image = reference.crop((0, 0, *size)), image.crop((0, 0, *size))
    expected, found = drawn(reference), drawn(image)
    if not count(expected):
        return ["MuPDF draws nothing"]
    problems = []
    covered, extra = shared(expected, found), shared(found, expected)
    if covered < MIN_SHARED:
        problems.append(f"draws {covered:.1%} of what MuPDF draws")
    if extra < MIN_SHARED:
        problems.append(f"{extra:.1%} of what it draws is where MuPDF draws")
    apart = color_apart(reference, image, expected, found)
    if apart is not None and apart > COLOR_TOLERANCE:
        problems.append(f"colors inside {apart} apart from MuPDF's")
    return problems


def check_file(pdf, work, reference_png=None, renderers=RENDERERS):
    """Returns the problems of one saved file, against MuPDF's image of it, or [reference_png] if given."""
    check = run("qpdf", "--check", pdf, stderr=subprocess.STDOUT)
    if check.returncode != 0:
        return [f"qpdf --check exits {check.returncode}"]
    with Image.open(reference_png or pdf[:-4] + ".png") as png:
        reference = png.convert("RGB")
    problems = []
    for renderer in renderers:
        images = render(renderer, pdf, 1, os.path.join(work, renderer), color=True, dpi=DPI,
                        forms=os.path.basename(pdf).startswith("field-"))
        if not images:
            problems.append(f"{renderer}: cannot draw it")
            continue
        with Image.open(images[0]) as rendered:
            problems += [f"{renderer}: {problem}" for problem in compare(reference, rendered.convert("RGB"))]
    if reference_png is None and os.path.exists(pdf[:-4] + ".txt"):
        problems += unread_lines(pdf, pdf[:-4] + ".txt")
    return problems


def letters(text):
    """[text] without what readers add or leave out as they like: spaces, and the marks of direction, with joined letters apart."""
    return "".join(c for c in unicodedata.normalize("NFKC", text) if not c.isspace() and unicodedata.category(c) not in ("Cf", "Cc"))


def unread_lines(pdf, expected):
    """The lines of the file [expected] that Poppler or PDFium does not read in the page's text of [pdf]."""
    with open(expected, encoding="utf-8") as file:
        lines = file.read().splitlines()
    by_pdfium = run(sys.executable, "-I", os.path.join(HERE, "text-pdfium.py"), "1",
                    text_in=json.dumps([{"path": pdf, "password": None}]), stderr=subprocess.PIPE)
    if by_pdfium.returncode != 0:
        return [f"pdfium: its text could not be read: {by_pdfium.stderr}"]
    readers = {
        "poppler": run("pdftotext", "-enc", "UTF-8", pdf, "-").stdout,
        "pdfium": "".join(json.loads(by_pdfium.stdout)[0] or []),
    }
    problems = []
    for reader, text in readers.items():
        read = letters(text)
        problems += [f"{reader}: does not read {line!r}" for line in lines if letters(line) not in read]
    return problems


def problems_of(pdf, reference_png=None, renderers=RENDERERS):
    work = tempfile.mkdtemp(prefix="interop-")
    try:
        return check_file(pdf, work, reference_png, renderers)
    finally:
        shutil.rmtree(work)


def self_test(folder):
    """
    In each renderer, a file must fail against MuPDF's image of another that differs in shape, in color only, or only in
    a small part (a line's ending), and pass against its own.
    """
    failures = 0
    recolored = tempfile.mkdtemp(prefix="interop-recolored-")
    try:
        failures += recolored_failures(folder, recolored)
    finally:
        shutil.rmtree(recolored)
    for renderer in RENDERERS:
        for drawn_as, expected, difference in PLANTED:
            pdf, png = (os.path.join(folder, f"{name}.{kind}") for name, kind in ((drawn_as, "pdf"), (expected, "png")))
            if not problems_of(pdf, png, (renderer,)):
                print(f"FAIL  {renderer}: {difference} was accepted ({drawn_as} against MuPDF's {expected})")
                failures += 1
            if problems_of(pdf, renderers=(renderer,)):
                print(f"FAIL  {renderer}: {drawn_as} was rejected against MuPDF's own image of it")
                failures += 1
    if not failures:
        differences = [d for _, _, d in PLANTED] + ["thin drawings in another color"]
        print(f"OK    self-test: {', '.join(differences)} rejected in each of {', '.join(RENDERERS)}")
    return failures


def recolored_failures(folder, work):
    """In each renderer, thin drawings must fail against MuPDF's image of them with red and blue swapped."""
    failures = 0
    for name in RECOLORED:
        with Image.open(os.path.join(folder, f"{name}.png")) as png:
            red, green, blue = png.convert("RGB").split()
        swapped = os.path.join(work, f"{name}.png")
        Image.merge("RGB", (blue, green, red)).save(swapped)
        for renderer in RENDERERS:
            if not problems_of(os.path.join(folder, f"{name}.pdf"), swapped, (renderer,)):
                print(f"FAIL  {renderer}: {name} was accepted against MuPDF's image of it in other colors")
                failures += 1
    return failures


# Pairs of samples that differ: the file drawn, the one whose MuPDF image it is checked against, and how they differ.
PLANTED = (
    ("shape-ellipse", "shape-rectangle", "another shape"),
    ("shape-rectangle-translucent", "shape-rectangle-filled", "another color"),
    ("line-openarrow", "line-closedarrow", "another line ending"),
    ("stamp-dated", "stamp-approved", "other words"),
)

# Drawings too thin to have an inside, blue or red, which must fail against MuPDF's image of them with red and blue swapped.
RECOLORED = ("ink-pen", "mark-strikeout", "line-none", "textbox-callout")


def main(args):
    if args:
        print(__doc__)
        return 2
    serials = devices()
    if not serials:
        print("FAIL  no device connected")
        return 1
    failures = 0
    self_tested = False
    for serial in serials:
        folder = pull(serial)
        names = sorted(n for n in os.listdir(folder) if n.endswith(".pdf")) if folder else []
        if len(names) < MIN_FILES:
            print(f"FAIL  {serial}: {len(names)} files saved, expected {MIN_FILES} (did InteropFilesTest run?)")
            failures += 1
            continue
        # The measures are the same for every device: proving once that they catch a difference is enough.
        failed = 0 if self_tested else self_test(folder)
        self_tested = True
        # Processes, as comparing the images is work for Python itself, which threads would do one after the other.
        with concurrent.futures.ProcessPoolExecutor(max_workers=max(1, (os.cpu_count() or 2) // 2)) as pool:
            found = list(pool.map(problems_of, [os.path.join(folder, name) for name in names]))
        for name, problems in zip(names, found):
            for problem in problems:
                print(f"FAIL  {serial} {name}: {problem}")
            failed += bool(problems)
        if not failed:
            print(f"OK    {serial}: {len(names)} files drawn alike in MuPDF, {', '.join(RENDERERS)}")
        failures += failed
    return 1 if failures else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
