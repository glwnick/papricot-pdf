#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 The Papricot Authors
# SPDX-License-Identifier: AGPL-3.0-or-later
"""Says what PDFium finds under the redaction marks applied to a page (tools/corpus/check-redacted.py): the letters it reads
there, and what it draws there once the areas that cover the marks, the last things the page draws, are taken off again.

Usage: marks-pdfium.py ORIGINAL REDACTED [ORIGINAL REDACTED ...]
Next to each REDACTED, a file with .json added to its name says what CorpusRedactionTest marked: the page, and for each mark
its corners in shares of the page as it is shown. Prints a line for each pair: {"letters": those under the marks, "detail":
[for each mark, how many of its pixels differ from the one before them], "before": the same of the original, "pixels": [how
many it has], "turned": whether the page is shown turned}, or {"error": why there is none}.
"""

import ctypes
import json
import os
import resource
import sys

# Importing a sibling script must not leave a bytecode cache in the source tree.
sys.dont_write_bytecode = True
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from fetch import pypdfium2_dir  # noqa: E402

sys.path.insert(0, pypdfium2_dir())
import numpy  # noqa: E402
import pypdfium2  # noqa: E402

FINE = 1_000_000
RESOLUTION = 100 / 72
LONGEST = 1600

# Pixels next to a mark's edge are left out, as smoothing mixes them with what is beside.
EDGE_PIXELS = 3

# A letter is under a mark if its middle is at least this far inside, in shares of the page.
INSIDE = 0.002
STEP = 40

# In shares of the page.
THINNEST = 0.0005


def depth(corners, x, y):
    """How far a point, or each of many, is inside a four-sided area, from its nearest side; negative outside."""
    sides = []
    for (x0, y0), (x1, y1) in zip(corners, corners[1:] + corners[:1]):
        length = ((x1 - x0) ** 2 + (y1 - y0) ** 2) ** 0.5
        if not length:
            return x * 0 - 1
        sides.append(((x1 - x0) * (y - y0) - (y1 - y0) * (x - x0)) / length)
    return numpy.maximum(numpy.minimum.reduce(sides), -numpy.maximum.reduce(sides))


def letters_under(page, marks):
    text = page.get_textpage()
    found = []
    for index in range(text.count_chars()):
        letter = text.get_text_range(index, 1)
        if not letter.isalnum():
            continue
        left, bottom, right, top = text.get_charbox(index)
        if left == right or bottom == top:
            continue
        x, y = ctypes.c_int(), ctypes.c_int()
        pypdfium2.raw.FPDF_PageToDevice(page, 0, 0, FINE, FINE, 0, (left + right) / 2, (bottom + top) / 2, x, y)
        if any(depth(mark, x.value / FINE, y.value / FINE) > INSIDE for mark in marks):
            found.append(letter)
    return "".join(found)


def details(page, marks):
    """For each mark, how many of the pixels in it differ from the one before them, and how many there are."""
    scale = min(RESOLUTION, LONGEST / max(page.get_size()))
    picture = page.render(scale=scale, grayscale=True, draw_annots=False).to_numpy()
    picture = picture.reshape(picture.shape[0], picture.shape[1]).astype("int16")
    height, width = picture.shape
    found, sizes = [], []
    for mark in marks:
        corners = [(x * width, y * height) for x, y in mark]
        xs, ys = [x for x, _ in corners], [y for _, y in corners]
        left, right = max(1, int(min(xs))), min(width, int(max(xs)) + 1)
        top, bottom = max(0, int(min(ys))), min(height, int(max(ys)) + 1)
        if left >= right or top >= bottom:
            found.append(0)
            sizes.append(0)
            continue
        across, down = numpy.meshgrid(numpy.arange(left, right) + 0.5, numpy.arange(top, bottom) + 0.5)
        inside = depth(corners, across, down) > EDGE_PIXELS
        steps = abs(picture[top:bottom, left:right] - picture[top:bottom, left - 1:right - 1]) > STEP
        found.append(int((steps & inside).sum()))
        sizes.append(int(inside.sum()))
    return found, sizes


def is_seen(mark):
    """Whether a mark has any area; those of letters without a width have none, and PDFium keeps no such shape."""
    return all(max(side) - min(side) > THINNEST for side in zip(*mark))


def found_in(original, redacted):
    with open(redacted + ".json", encoding="utf-8") as file:
        told = json.load(file)
    marks = [mark for mark in (list(zip(mark[::2], mark[1::2])) for mark in told["marks"]) if is_seen(mark)]
    try:
        first = pypdfium2.PdfDocument(original)
        before = first[told["page"]]
        if not all(before.get_size()):
            return {"error": "unreadable: the page has no size"}
        unmarked = details(before, marks)[0]
    except pypdfium2.PdfiumError as e:
        return {"error": f"unreadable: {e}"}
    second = pypdfium2.PdfDocument(redacted)
    after = second[told["page"]]
    letters = letters_under(after, marks)
    covers = list(after.get_objects(max_depth=1))[-len(marks):]
    if len(covers) < len(marks) or any(cover.type != pypdfium2.raw.FPDF_PAGEOBJ_PATH for cover in covers):
        return {"error": "the page does not end with the areas that cover the marks"}
    for cover in covers:
        after.remove_obj(cover)
    detail, pixels = details(after, marks)
    return {"letters": letters, "detail": detail, "before": unmarked, "pixels": pixels, "turned": bool(after.get_rotation())}


def main(paths):
    resource.setrlimit(resource.RLIMIT_CORE, (1, 1))
    for original, redacted in zip(paths[::2], paths[1::2]):
        try:
            found = found_in(original, redacted)
        except pypdfium2.PdfiumError as e:
            found = {"error": f"PDFium cannot open what was written: {e}"}
        print(json.dumps(found), flush=True)
    return 0


if __name__ == "__main__":
    if len(sys.argv) < 3 or len(sys.argv) % 2 == 0:
        print(__doc__)
        sys.exit(2)
    sys.exit(main(sys.argv[1:]))
