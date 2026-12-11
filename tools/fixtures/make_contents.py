#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 The Papricot Authors
# SPDX-License-Identifier: AGPL-3.0-or-later
"""Writes contents.pdf, the engine contract's document with an outline and links, to the path given as the only argument.

Six A5 pages (ContentsDocument in :core:testing describes them). The first is a printed table of contents with a link in
every line; the outline is nested, and both lead to places written in the ways real files write them: explicit and named
destinations of several kinds, actions, web addresses with and without a scheme, and an address no reader should open.
The output is deterministic: the same script writes the same bytes.

    python3 -I tools/fixtures/make_contents.py core/testing/src/main/assets/papricot-fixtures/contents.pdf
"""

import sys
from pathlib import Path

WIDTH, HEIGHT = 420, 595
PAGE_COUNT = 6
# Object numbers: 1 catalog, 2 page tree, 3 font, then pages, contents, links and outline items.
PAGE, CONTENT, LINK, ITEM = 10, 20, 30, 50

# Lines of the first page and where their links lead.
LINKS = [
    ("1 Introduction", "/Dest [%d 0 R /XYZ 40 500 null]" % (PAGE + 1)),
    ("2 Methods", "/Dest (methods)"),
    ("Last page", "/A << /S /Named /N /LastPage >>"),
    ("https://example.org/a?b=c", "/A << /S /URI /URI (https://example.org/a?b=c) >>"),
    ("www.example.com", "/A << /S /URI /URI (www.example.com/page) >>"),
    ("Run a script", "/A << /S /URI /URI (javascript:alert\\(1\\)) >>"),
]

# Title, destination, children.
OUTLINE = [
    ("1 Introduction", "/Dest [%d 0 R /XYZ 40 500 null]" % (PAGE + 1), [
        ("1.1 Purpose", "/Dest [%d 0 R /XYZ null 250 null]" % (PAGE + 1), []),
    ]),
    ("2 Methods – Überblick", "/A << /S /GoTo /D (methods) >>", [
        ("2.1 Details", "/Dest [%d 0 R /Fit]" % (PAGE + 3), [
            ("2.1.1 A figure", "/Dest [%d 0 R /FitR 100 200 300 400]" % (PAGE + 4), []),
        ]),
    ]),
    ("Website", "/A << /S /URI /URI (https://example.org/a?b=c) >>", []),
    ("Notes", "", []),
]

HEADINGS = {
    1: [(500, "1 Introduction"), (250, "1.1 Purpose")],
    2: [(450, "2 Methods")],
    3: [(540, "2.1 Details")],
    4: [(400, "2.1.1 A figure")],
    5: [(540, "Notes")],
}


def text_string(text):
    """A PDF text string: plain where it can be, otherwise UTF-16BE with its byte order mark."""
    if text.isascii():
        return "(%s)" % text
    return "<FEFF" + text.encode("utf-16-be").hex().upper() + ">"


def line(size, x, y, text):
    return "BT /F1 %d Tf %d %d Td (%s) Tj ET" % (size, x, y, text)


def content(page):
    if page == 0:
        lines = [line(18, 40, 540, "Contents")]
        lines += [line(12, 40, 500 - 30 * i, text) for i, (text, _) in enumerate(LINKS)]
    else:
        lines = [line(18, 40, y - 18, text) for y, text in HEADINGS[page]]
        lines += [line(10, 40, y - 40 - 14 * i, "Text of this section, line %d." % (i + 1)) for y, _ in HEADINGS[page] for i in range(8)]
    stream = "\n".join(lines)
    return "<< /Length %d >>\nstream\n%s\nendstream" % (len(stream), stream)


def add_items(objects, items, parent):
    """Adds outline items below object [parent], which gets its first, last and count; returns how many there are."""
    numbers = []
    total = 0
    for title, destination, children in items:
        number = ITEM + sum(1 for n in objects if n >= ITEM)
        objects[number] = None
        numbers.append(number)
        below, count = add_items(objects, children, number)
        objects[number] = (title, destination, parent, below, count)
        total += 1 + count
    for i, number in enumerate(numbers):
        title, destination, parent_number, below, count = objects[number]
        near = ("/Prev %d 0 R " % numbers[i - 1] if i else "") + ("/Next %d 0 R " % numbers[i + 1] if i + 1 < len(numbers) else "")
        objects[number] = "<< /Title %s /Parent %d 0 R %s%s%s >>" % (text_string(title), parent_number, near, below, destination)
    below = "/First %d 0 R /Last %d 0 R /Count %d " % (numbers[0], numbers[-1], total) if numbers else ""
    return below, total


def build():
    pages = [PAGE + i for i in range(PAGE_COUNT)]
    links = [LINK + i for i in range(len(LINKS))]
    objects = {
        2: "<< /Type /Pages /Kids [%s] /Count %d >>" % (" ".join("%d 0 R" % n for n in pages), PAGE_COUNT),
        3: "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>",
        4: "<< /Names [(methods) [%d 0 R /FitH 450]] >>" % (PAGE + 2),
    }
    for i, number in enumerate(pages):
        annotations = " /Annots [%s]" % " ".join("%d 0 R" % n for n in links) if i == 0 else ""
        objects[number] = (
            "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 %d %d] /Resources << /Font << /F1 3 0 R >> >> /Contents %d 0 R%s >>"
            % (WIDTH, HEIGHT, CONTENT + i, annotations)
        )
        objects[CONTENT + i] = content(i)
    for i, (_, target) in enumerate(LINKS):
        bottom = 496 - 30 * i
        objects[links[i]] = "<< /Type /Annot /Subtype /Link /Rect [40 %d 240 %d] /Border [0 0 0] %s >>" % (bottom, bottom + 16, target)
    outlines = {}
    below, _ = add_items(outlines, OUTLINE, 5)
    objects.update(outlines)
    objects[5] = "<< /Type /Outlines %s>>" % below
    objects[1] = "<< /Type /Catalog /Pages 2 0 R /Outlines 5 0 R /Names << /Dests 4 0 R >> >>"

    out = bytearray(b"%PDF-1.7\n%\xe2\xe3\xcf\xd3\n")
    offsets = {}
    for number in sorted(objects):
        offsets[number] = len(out)
        out += b"%d 0 obj\n%s\nendobj\n" % (number, objects[number].encode("latin-1"))
    size = max(objects) + 1
    xref = len(out)
    out += b"xref\n0 %d\n0000000000 65535 f \n" % size
    for number in range(1, size):
        out += b"%010d 00000 n \n" % offsets[number] if number in offsets else b"0000000000 65535 f \n"
    out += b"trailer\n<< /Size %d /Root 1 0 R >>\nstartxref\n%d\n%%%%EOF\n" % (size, xref)
    return bytes(out)


def main():
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    Path(sys.argv[1]).write_bytes(build())


if __name__ == "__main__":
    main()
