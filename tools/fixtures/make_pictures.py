#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 The Papricot Authors
# SPDX-License-Identifier: AGPL-3.0-or-later
"""Writes pictures.pdf, the engine contract's document with pictures, to the path given as the only argument.

Two A4 pages (PicturesDocument in :core:testing describes them).
The first has a line of text and images of every kind a reading mode tells apart: a color photo, the same photo clipped
to its left half, a one-bit image, an image mask (a stencil filled with black) and the photo drawn at 30% opacity.
Only the first two are pictures; the others are drawn like text or as a faint effect.
The second page is a scan: one gray image that covers the whole page.
The output is deterministic: the same script writes the same bytes.

    python3 -I tools/fixtures/make_pictures.py core/testing/src/main/assets/papricot-fixtures/pictures.pdf
"""

import sys
import zlib
from pathlib import Path

WIDTH, HEIGHT = 595, 842

# A photo of 32 by 24 pixels in four colored quarters.
PHOTO_WIDTH, PHOTO_HEIGHT = 32, 24
QUARTERS = ((230, 120, 40), (40, 150, 200), (60, 170, 90), (200, 60, 120))


def photo():
    rows = []
    for y in range(PHOTO_HEIGHT):
        for x in range(PHOTO_WIDTH):
            rows.append(bytes(QUARTERS[(y >= PHOTO_HEIGHT // 2) * 2 + (x >= PHOTO_WIDTH // 2)]))
    return b"".join(rows)


def checker(size):
    """One bit per pixel, rows padded to whole bytes: a checkerboard of 2 by 2 squares."""
    out = bytearray()
    for y in range(size):
        bits = [((x // 2) + (y // 2)) % 2 for x in range(size)]
        for start in range(0, size, 8):
            byte = 0
            for bit in bits[start:start + 8]:
                byte = (byte << 1) | bit
            out.append(byte)
    return bytes(out)


def scan():
    """A gray page of 60 by 85 pixels: white, with darker lines where text would be."""
    out = bytearray()
    for y in range(85):
        gray = 60 if 10 <= y < 75 and y % 4 == 0 else 245
        out += bytes([gray] * 60)
    return bytes(out)


def image(dictionary, data):
    packed = zlib.compress(data, 9)
    return b"<< /Type /XObject /Subtype /Image %s /Filter /FlateDecode /Length %d >>\nstream\n" % (dictionary, len(packed)) + packed + b"\nendstream"


def stream(content):
    data = content.encode("latin-1")
    return b"<< /Length %d >>\nstream\n" % len(data) + data + b"\nendstream"


FIRST_PAGE = "\n".join([
    "BT /F1 14 Tf 72 780 Td (Night mode keeps pictures in their own colors.) Tj ET",
    # The photo, from x 72 to 312 and y 480 to 660.
    "q 240 0 0 180 72 480 cm /Photo Do Q",
    # The photo again, 200 by 150 from x 340, clipped to its left half.
    "q 340 480 100 150 re W n 200 0 0 150 340 480 cm /Photo Do Q",
    # A one-bit image, an image mask filled with black, and the photo at 30% opacity.
    "q 100 0 0 100 72 300 cm /Bits Do Q",
    "q 0 g 100 0 0 100 200 300 cm /Stencil Do Q",
    "q /Faint gs 100 0 0 100 340 300 cm /Photo Do Q",
])

SECOND_PAGE = "q %d 0 0 %d 0 0 cm /Scan Do Q" % (WIDTH, HEIGHT)


def build():
    objects = {
        1: b"<< /Type /Catalog /Pages 2 0 R >>",
        2: b"<< /Type /Pages /Kids [3 0 R 4 0 R] /Count 2 >>",
        3: b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 %d %d] /Resources << /Font << /F1 5 0 R >> "
           b"/XObject << /Photo 6 0 R /Bits 7 0 R /Stencil 8 0 R >> /ExtGState << /Faint 9 0 R >> >> /Contents 10 0 R >>"
           % (WIDTH, HEIGHT),
        4: b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 %d %d] /Resources << /XObject << /Scan 11 0 R >> >> /Contents 12 0 R >>"
           % (WIDTH, HEIGHT),
        5: b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>",
        6: image(b"/Width %d /Height %d /ColorSpace /DeviceRGB /BitsPerComponent 8" % (PHOTO_WIDTH, PHOTO_HEIGHT), photo()),
        7: image(b"/Width 16 /Height 16 /ColorSpace /DeviceGray /BitsPerComponent 1", checker(16)),
        8: image(b"/Width 16 /Height 16 /ImageMask true /BitsPerComponent 1", checker(16)),
        9: b"<< /Type /ExtGState /ca 0.3 >>",
        10: stream(FIRST_PAGE),
        11: image(b"/Width 60 /Height 85 /ColorSpace /DeviceGray /BitsPerComponent 8", scan()),
        12: stream(SECOND_PAGE),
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
