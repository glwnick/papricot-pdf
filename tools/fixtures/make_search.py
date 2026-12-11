#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 The Papricot Authors
# SPDX-License-Identifier: AGPL-3.0-or-later
"""Writes search.pdf, the engine contract's document for searching, to the path given as the only argument.

Two A5 pages (SearchDocument in :core:testing describes them) with letters in both cases, accents, words inside other
words, a word hyphenated over two lines and a phrase that goes on in the next line.
The output is deterministic: the same script writes the same bytes.

    python3 -I tools/fixtures/make_search.py core/testing/src/main/assets/papricot-fixtures/search.pdf
"""

import sys
from pathlib import Path

WIDTH, HEIGHT = 420, 595
LEFT, SIZE, LEADING = 40, 12, 15

# Paragraphs of each page: the height of the first baseline, and the lines.
PAGES = [
    [
        (540, ["The cat sat on the mat. Concatenate, said the Cat."]),
        (480, ["A café is not a cafe, and CAFÉ is louder."]),
        (420, ["This long word is hyphen-", "ated, and a phrase that", "wraps goes on in the next line."]),
    ],
    [(540, ["Another page, another cat."])],
]


def text(value):
    return value.replace("\\", "\\\\").replace("(", "\\(").replace(")", "\\)")


def content(paragraphs):
    lines = []
    for top, paragraph in paragraphs:
        for i, line in enumerate(paragraph):
            lines.append("BT /F1 %d Tf %d %d Td (%s) Tj ET" % (SIZE, LEFT, top - LEADING * i, text(line)))
    stream = "\n".join(lines)
    return "<< /Length %d >>\nstream\n%s\nendstream" % (len(stream), stream)


def build():
    count = len(PAGES)
    objects = [
        "<< /Type /Catalog /Pages 2 0 R >>",
        "<< /Type /Pages /Kids [%s] /Count %d >>" % (" ".join("%d 0 R" % (4 + i) for i in range(count)), count),
        "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>",
    ]
    for i in range(count):
        objects.append(
            "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 %d %d] /Resources << /Font << /F1 3 0 R >> >> /Contents %d 0 R >>"
            % (WIDTH, HEIGHT, 4 + count + i)
        )
    objects += [content(page) for page in PAGES]

    out = bytearray(b"%PDF-1.7\n%\xe2\xe3\xcf\xd3\n")
    offsets = []
    for number, value in enumerate(objects, 1):
        offsets.append(len(out))
        out += b"%d 0 obj\n%s\nendobj\n" % (number, value.encode("cp1252"))
    xref = len(out)
    out += b"xref\n0 %d\n0000000000 65535 f \n" % (len(objects) + 1)
    out += b"".join(b"%010d 00000 n \n" % offset for offset in offsets)
    out += b"trailer\n<< /Size %d /Root 1 0 R >>\nstartxref\n%d\n%%%%EOF\n" % (len(objects) + 1, xref)
    return bytes(out)


def main():
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    Path(sys.argv[1]).write_bytes(build())


if __name__ == "__main__":
    main()
