#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 The Papricot Authors
# SPDX-License-Identifier: AGPL-3.0-or-later
"""Checks the files with marked text that CorpusTextMarkupTest saved on each connected device (docs/adr/0039-text-markup.md).

The test marks a word on page 1 of corpus files written from right to left and in vertical lines, once with each kind of
mark (highlight, underline, strikeout, squiggly), and saves each into /data/local/tmp/papricot-corpus-marked on the
device as NAME-KIND.pdf, NAME being the original's file name. It also writes a filled text box in each of several
scripts on a blank corpus page (docs/adr/0042-text-boxes.md), saved as NAME-textbox_SCRIPT.pdf. This script pulls those
files and checks each:
  - against its original with `roundtrip.py --annotated`: no worse in qpdf, the same pages rendering the same in Poppler
    and Ghostscript without their annotations, and exactly the one annotation more;
  - that Poppler and Ghostscript draw the mark, and draw it alike: the pixels it changes on page 1 are the same ones in
    both but for a pixel at its edges, where anti-aliasing differs, and inside it they have nearly the same colors;
  - for a text box, that every font it is drawn with is embedded, and that both draw its text in it, as many of its
    pixels in the one as in the other.

Usage: check-marked.py   (devices from `adb devices`; run after the device tests)
"""

import os
import shutil
import subprocess
import sys
import tempfile

# Importing a sibling script must not leave a bytecode cache in the source tree.
sys.dont_write_bytecode = True
HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
from fetch import corpus_dir  # noqa: E402
from PIL import Image, ImageChops, ImageFilter, ImageStat  # noqa: E402
from roundtrip import run, validate  # noqa: E402

ROOT = os.path.dirname(os.path.dirname(HERE))
ADB = os.path.join(os.environ.get("ANDROID_HOME") or os.path.expanduser("~/Android/Sdk"), "platform-tools", "adb")
ON_DEVICE = "/data/local/tmp/papricot-corpus-marked"
PULLED = os.path.join(ROOT, "build", "corpus-marked")
KINDS = ("highlight", "underline", "strikeout", "squiggly")
TEXT_BOX = "textbox_"
# A text box's letters cover a pixel where it is this far from the fill in a channel: half of red text on yellow.
LETTER = 128
# Both renderers draw about as many such pixels, within this share.
TEXT_SHARE_TOLERANCE = 0.15
MIN_TEXT_PIXELS = 500
FILL = (0xFF, 0xEB, 0x3B)
# Pixels at the fill's edge, which anti-aliasing blends with the border, are not counted.
FILL_EDGE = 2
# A mark's lines are a sixteenth of the text's height wide: at this resolution, several pixels for text of 10 points.
DPI = 300
# A pixel belongs to the mark where drawing the annotations changed its gray level by more than this.
CHANGED = 16
# The share of the mark one renderer draws that the other draws too, or beside it.
MIN_SHARED = 0.97
# How far apart, per channel, the two renderers' mean colors inside the mark may be.
COLOR_TOLERANCE = 24


def devices():
    out = subprocess.run([ADB, "devices"], stdout=subprocess.PIPE, text=True, check=True).stdout
    return [line.split()[0] for line in out.splitlines()[1:] if line.strip().endswith("\tdevice")]


def pull(serial):
    """Pulls the device's marked files; returns the folder they are in, or None if the device has none."""
    target = os.path.join(PULLED, serial)
    shutil.rmtree(target, ignore_errors=True)
    os.makedirs(os.path.dirname(target), exist_ok=True)
    result = subprocess.run([ADB, "-s", serial, "pull", ON_DEVICE, target], stdout=subprocess.DEVNULL,
                            stderr=subprocess.PIPE, text=True)
    return target if result.returncode == 0 and os.path.isdir(target) else None


def originals(corpus):
    """The corpus files by file name without its extension; names found more than once are left out."""
    found, twice = {}, set()
    for directory, _, names in os.walk(corpus):
        for name in names:
            if name.lower().endswith(".pdf"):
                stem = name[:-4]
                if stem in found:
                    twice.add(stem)
                found[stem] = os.path.join(directory, name)
    return {stem: path for stem, path in found.items() if stem not in twice}


def page_one(renderer, path, out_dir, annotations):
    """Page 1 rendered in color, with or without its annotations; None if the renderer gave none."""
    os.makedirs(out_dir, exist_ok=True)
    if renderer == "poppler":
        hide = [] if annotations else ["-hide-annotations"]
        run("pdftoppm", "-r", str(DPI), *hide, "-f", "1", "-l", "1", "-singlefile", path, os.path.join(out_dir, "p"))
    else:
        hide = [] if annotations else ["-dShowAnnots=false"]
        run("gs", "-q", "-dNOPAUSE", "-dBATCH", "-dSAFER", "-sDEVICE=ppmraw", f"-r{DPI}", *hide, "-dFirstPage=1",
            "-dLastPage=1", f"-sOutputFile={os.path.join(out_dir, 'p.ppm')}", path)
    images = [os.path.join(out_dir, name) for name in os.listdir(out_dir)]
    return Image.open(images[0]).convert("RGB") if images else None


def mark_of(renderer, written, work):
    """
    The mask of the pixels the annotations change on page 1 in [renderer] (255 where they do), and the annotated image;
    a problem string and None if there are none.
    """
    marked = page_one(renderer, written, os.path.join(work, renderer, "marked"), annotations=True)
    plain = page_one(renderer, written, os.path.join(work, renderer, "plain"), annotations=False)
    if marked is None or plain is None or marked.size != plain.size:
        return f"{renderer} did not render page 1", None
    mask = ImageChops.difference(marked, plain).convert("L").point(lambda level: 255 if level > CHANGED else 0)
    if mask.getbbox() is None:
        return f"{renderer} draws no mark", None
    return mask, marked


def count(mask):
    return mask.histogram()[255]


def shared(mask, other):
    """The share of [mask] that [other] has too, or a pixel beside it."""
    return count(ImageChops.multiply(mask, other.filter(ImageFilter.MaxFilter(3)))) / count(mask)


def far_from(image, color, distance=CHANGED):
    """The mask of the pixels of [image] further than [distance] from [color] in any channel (255 where they are)."""
    red, green, blue = ImageChops.difference(image, Image.new("RGB", image.size, color)).split()
    farthest = ImageChops.lighter(ImageChops.lighter(red, green), blue)
    return farthest.point(lambda level: 255 if level > distance else 0)


def text_pixels(image):
    """
    How many pixels inside a text box's fill in [image] its letters cover at least half of. The fill is inside the box's
    border, and a callout's line ends at the border, so neither is counted. Ghostscript draws text without
    anti-aliasing, Poppler with it: pixels half covered are the ones both count alike.
    """
    filled = ImageChops.invert(far_from(image, FILL)).getbbox()
    if filled is None:
        return 0
    left, top, right, bottom = filled
    inside = image.crop((left + FILL_EDGE, top + FILL_EDGE, right - FILL_EDGE, bottom - FILL_EDGE))
    return count(far_from(inside, FILL, LETTER))


def unembedded_fonts(path):
    """The fonts [path] uses that it does not embed, as pdffonts lists them."""
    out = run("pdffonts", path).stdout.splitlines()
    rows = [line for line in out[2:] if line.strip()]
    # The column "emb" is the fifth from the end of each row, before "sub", "uni" and the object's number and generation.
    return [row.split()[0] for row in rows if row.split()[-5] != "yes"]


def check_text(written, poppler_image, ghostscript_image):
    """The first problem of a text box's text in [written], or None."""
    missing = unembedded_fonts(written)
    if missing:
        return f"fonts not embedded: {', '.join(missing)}"
    counts = [text_pixels(poppler_image), text_pixels(ghostscript_image)]
    if min(counts) < MIN_TEXT_PIXELS:
        return f"the text box's text is not drawn ({counts[0]} pixels in Poppler, {counts[1]} in Ghostscript)"
    if abs(counts[0] - counts[1]) > TEXT_SHARE_TOLERANCE * max(counts):
        return f"Poppler and Ghostscript draw the text box's text unlike ({counts[0]} and {counts[1]} pixels)"
    return None


def check(original, written, text_box=False):
    """Returns the first problem of [written], or None."""
    problems = validate(original, written, annotated=True)
    if problems:
        return problems[0]
    with tempfile.TemporaryDirectory() as work:
        poppler, poppler_image = mark_of("poppler", written, work)
        if isinstance(poppler, str):
            return poppler
        ghostscript, ghostscript_image = mark_of("ghostscript", written, work)
        if isinstance(ghostscript, str):
            return ghostscript
        # The two round the page's size in pixels differently; the page starts at the top left in both.
        size = tuple(map(min, poppler_image.size, ghostscript_image.size))
        if max(map(abs, map(int.__sub__, poppler_image.size, ghostscript_image.size))) > 1:
            return f"page 1 is {poppler_image.size} in Poppler, {ghostscript_image.size} in Ghostscript"
        area = (0, 0) + size
        poppler, ghostscript = poppler.crop(area), ghostscript.crop(area)
        alike = min(shared(poppler, ghostscript), shared(ghostscript, poppler))
        if alike < MIN_SHARED:
            return f"Poppler and Ghostscript draw the mark in different places ({alike:.3f} of it alike)"
        # Inside the mark, away from the edges that anti-aliasing blends with the page.
        inside = ImageChops.multiply(poppler.filter(ImageFilter.MinFilter(3)), ghostscript.filter(ImageFilter.MinFilter(3)))
        if inside.getbbox() is None:
            return "the mark is too thin to compare its colors"
        colors = [ImageStat.Stat(image.crop(area), inside).mean for image in (poppler_image, ghostscript_image)]
        if max(abs(a - b) for a, b in zip(*colors)) > COLOR_TOLERANCE:
            return f"Poppler and Ghostscript draw the mark in different colors ({colors[0]} and {colors[1]})"
        if text_box:
            return check_text(written, poppler_image, ghostscript_image)
    return None


def main():
    serials = devices()
    if not serials:
        print("No device or emulator connected.", file=sys.stderr)
        return 1
    by_name = originals(corpus_dir())
    failed = checked = 0
    for serial in serials:
        folder = pull(serial)
        if folder is None:
            print(f"FAIL  {serial} has no marked corpus files; CorpusTextMarkupTest must run first")
            return 1
        names = sorted(os.listdir(folder))
        if not names:
            print(f"FAIL  {serial} saved no marked files")
            return 1
        for name in names:
            stem, _, kind = name[:-4].rpartition("-")
            original = by_name.get(stem)
            text_box = kind.startswith(TEXT_BOX)
            if (kind not in KINDS and not text_box) or original is None:
                problem = "not a marked corpus file"
            else:
                try:
                    problem = check(original, os.path.join(folder, name), text_box)
                except subprocess.TimeoutExpired:
                    problem = "a validator timed out"
            checked += 1
            if problem:
                failed += 1
                print(f"FAIL  {serial} {name}\t{problem}")
    if failed:
        print(f"FAIL  {failed} of {checked} marked files")
        return 1
    print(f"OK    {checked} marked files drawn alike in Poppler and Ghostscript")
    return 0


if __name__ == "__main__":
    sys.exit(main())
