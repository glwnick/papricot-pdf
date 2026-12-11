#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 The Papricot Authors
# SPDX-License-Identifier: AGPL-3.0-or-later
"""Writes print.pdf and print-encrypted.pdf, the documents the print tests send to a printer, to the folder given as the
only argument.

Three pages of two sizes and both orientations (US Letter, US Letter, A4 landscape), each with one black square in a
different quarter of the page, so a test can tell from a printed page's pixels which page it is and that it is the
right way up: the top left quarter on page 1, the top right on page 2, the bottom left on page 3 (PrintDocument in
:core:testing describes them).
print-encrypted.pdf is the same document encrypted by qpdf with 128-bit AES and an owner password only: it opens without
a password and denies printing, which the app does not enforce (docs/adr/0028-print.md).
qpdf's testing options fix the file's ID and the AES vectors, so the same script and qpdf write the same bytes (made
with qpdf 12.3.2).

    python3 -I tools/fixtures/make_print.py core/testing/src/main/assets/papricot-fixtures
"""

import subprocess
import sys
from pathlib import Path

LETTER = (612, 792)
A4_LANDSCAPE = (842, 595)
SIZES = [LETTER, LETTER, A4_LANDSCAPE]
# The quarter each page marks, as (column, row) from the top left.
QUARTERS = [(0, 0), (1, 0), (0, 1)]
OWNER_PASSWORD = "papricot-owner"


def square(size, quarter):
    """A black square in the middle of the page's [quarter], a third as wide as the shorter side of the quarter."""
    width, height = size
    side = min(width, height) / 2 / 3
    column, row = quarter
    centre_x = width / 4 * (1 + 2 * column)
    # PDF counts from the bottom; row 0 is the top half.
    centre_y = height - height / 4 * (1 + 2 * row)
    return "0 g %.2f %.2f %.2f %.2f re f" % (centre_x - side / 2, centre_y - side / 2, side, side)


def build():
    # Object numbers: 1 catalog, 2 page tree, then for each page its contents and the page.
    objects = {
        1: "<< /Type /Catalog /Pages 2 0 R >>",
    }
    pages = []
    for index, (size, quarter) in enumerate(zip(SIZES, QUARTERS)):
        contents = 3 + 2 * index
        page = contents + 1
        stream = square(size, quarter)
        objects[contents] = "<< /Length %d >>\nstream\n%s\nendstream" % (len(stream), stream)
        objects[page] = "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 %d %d] /Resources << >> /Contents %d 0 R >>" % (size + (contents,))
        pages.append(page)
    objects[2] = "<< /Type /Pages /Kids [%s] /Count %d >>" % (" ".join("%d 0 R" % n for n in pages), len(pages))

    out = bytearray(b"%PDF-1.7\n%\xe2\xe3\xcf\xd3\n")
    offsets = {}
    for number in sorted(objects):
        offsets[number] = len(out)
        out += b"%d 0 obj\n%s\nendobj\n" % (number, objects[number].encode("latin-1"))
    size = max(objects) + 1
    xref = len(out)
    out += b"xref\n0 %d\n0000000000 65535 f \n" % size
    for number in range(1, size):
        out += b"%010d 00000 n \n" % offsets[number]
    out += b"trailer\n<< /Size %d /Root 1 0 R >>\nstartxref\n%d\n%%%%EOF\n" % (size, xref)
    return bytes(out)


def main():
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    output = Path(sys.argv[1])
    plain = output / "print.pdf"
    plain.write_bytes(build())
    subprocess.run(
        [
            "qpdf", "--static-id", "--static-aes-iv",
            "--encrypt", "--user-password=", "--owner-password=" + OWNER_PASSWORD, "--bits=128", "--use-aes=y",
            "--print=none", "--", str(plain), str(output / "print-encrypted.pdf"),
        ],
        check=True,
    )


if __name__ == "__main__":
    main()
