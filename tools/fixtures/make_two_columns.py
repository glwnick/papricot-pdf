#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 The Papricot Authors
# SPDX-License-Identifier: AGPL-3.0-or-later
"""Writes two-columns.pdf, the engine contract's document with two columns of text, to the path given as the only argument.

One A4 page with two columns of 10-point Helvetica, each 40 lines, the left one from x 56 to 276 points and the right one
from x 319 to 539 (TwoColumnsDocument in :core:testing describes them), so an engine must report separate text blocks
for the columns. The output is deterministic: the same script writes the same bytes.

    python3 -I tools/fixtures/make_two_columns.py core/testing/src/main/assets/papricot-fixtures/two-columns.pdf
"""

import sys
from pathlib import Path

WORDS = "the reader opens a page and every column of text reads from top to bottom before the next one starts".split()
LINES = 40
COLUMNS = (56, 319)


def line(column, index):
    words = [WORDS[(column * 7 + index * 3 + i) % len(WORDS)] for i in range(6)]
    return " ".join(words)


def content():
    parts = ["BT", "/F1 10 Tf", "12 TL"]
    for column, x in enumerate(COLUMNS):
        parts.append("1 0 0 1 %d 780 Tm" % x)
        for index in range(LINES):
            parts.append("(%s) Tj T*" % line(column, index))
    parts.append("ET")
    return "\n".join(parts).encode("latin-1")


def build():
    stream = content()
    objects = {
        1: b"<< /Type /Catalog /Pages 2 0 R >>",
        2: b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
        3: b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 595 842] /Resources << /Font << /F1 5 0 R >> >> /Contents 4 0 R >>",
        4: b"<< /Length %d >>\nstream\n" % len(stream) + stream + b"\nendstream",
        5: b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>",
    }
    out = bytearray(b"%PDF-1.7\n%\xe2\xe3\xcf\xd3\n")
    offsets = {}
    for number in sorted(objects):
        offsets[number] = len(out)
        out += b"%d 0 obj\n" % number + objects[number] + b"\nendobj\n"
    xref = len(out)
    out += b"xref\n0 %d\n0000000000 65535 f \n" % (len(objects) + 1)
    for number in sorted(objects):
        out += b"%010d 00000 n \n" % offsets[number]
    out += b"trailer\n<< /Size %d /Root 1 0 R >>\nstartxref\n%d\n%%%%EOF\n" % (len(objects) + 1, xref)
    return bytes(out)


def main():
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    Path(sys.argv[1]).write_bytes(build())


if __name__ == "__main__":
    main()
