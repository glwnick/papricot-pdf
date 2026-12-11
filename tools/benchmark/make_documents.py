#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 The Papricot Authors
# SPDX-License-Identifier: AGPL-3.0-or-later
"""Writes the PDFs the benchmarks open, into the directory given as the only argument.

Each document stands for a kind of file people open, and stresses a different part of the engine:

- text-1000.pdf: a 1,000-page text document (a book or long report): parsing a large file, text layout, fonts.
- scan-10.pdf: ten scanned pages as full-page JPEG images (a phone or office scan): image decoding and scaling.
- vector-3.pdf: three dense vector drawings (a map or technical drawing): the rasterizer.

The output is deterministic: the same script writes the same bytes, so benchmark results stay comparable.
Needs Pillow for the JPEG pages.
"""

import io
import random
import sys
import zlib
from pathlib import Path

from PIL import Image, ImageDraw, ImageFilter

A4 = (595, 842)
WORDS = (
    "the of and to in is that for it as with was on be by this are or from at which an have not but all they "
    "their more one can has were been when there will also would its new other into some time these may page "
    "document reader file open render text image font layout value table figure section chapter result data "
    "system process method number example second first between under while during without because however"
).split()


class PdfWriter:
    """A minimal PDF 1.7 writer: numbered objects, a page tree, a classic cross-reference table."""

    def __init__(self):
        self.objects = []  # bytes of each object body, index + 1 is the object number

    def reserve(self):
        self.objects.append(None)
        return len(self.objects)

    def set(self, number, body):
        self.objects[number - 1] = body if isinstance(body, bytes) else body.encode("latin-1")

    def add(self, body):
        number = self.reserve()
        self.set(number, body)
        return number

    def stream(self, data, extra="", compress=True):
        if compress:
            data = zlib.compress(data, 9)
            extra = "/Filter /FlateDecode " + extra
        return self.add(f"<< /Length {len(data)} {extra}>>\nstream\n".encode("latin-1") + data + b"\nendstream")

    def write(self, path, pages_number, catalog_number):
        out = io.BytesIO()
        out.write(b"%PDF-1.7\n%\xe2\xe3\xcf\xd3\n")
        offsets = []
        for number, body in enumerate(self.objects, start=1):
            assert body is not None, f"object {number} was reserved but never written"
            offsets.append(out.tell())
            out.write(f"{number} 0 obj\n".encode("latin-1") + body + b"\nendobj\n")
        xref = out.tell()
        out.write(f"xref\n0 {len(self.objects) + 1}\n0000000000 65535 f \n".encode("latin-1"))
        for offset in offsets:
            out.write(f"{offset:010d} 00000 n \n".encode("latin-1"))
        out.write(f"trailer\n<< /Size {len(self.objects) + 1} /Root {catalog_number} 0 R >>\n".encode("latin-1"))
        out.write(f"startxref\n{xref}\n%%EOF\n".encode("latin-1"))
        Path(path).write_bytes(out.getvalue())


def document(path, page_contents, resources):
    """Writes a document whose pages have the given content stream numbers and shared resources."""
    writer, contents = page_contents
    pages_number = writer.reserve()
    kids = []
    for content in contents:
        kids.append(writer.add(
            f"<< /Type /Page /Parent {pages_number} 0 R /MediaBox [0 0 {A4[0]} {A4[1]}] "
            f"/Resources {resources(content)} /Contents {content['stream']} 0 R >>"
        ))
    writer.set(pages_number, f"<< /Type /Pages /Count {len(kids)} /Kids [{' '.join(f'{k} 0 R' for k in kids)}] >>")
    catalog = writer.add(f"<< /Type /Catalog /Pages {pages_number} 0 R >>")
    writer.write(path, pages_number, catalog)


def text_document(path, pages=1000):
    rng = random.Random(1000)
    writer = PdfWriter()
    font = writer.add("<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>")
    bold = writer.add("<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica-Bold /Encoding /WinAnsiEncoding >>")
    contents = []
    for page in range(pages):
        lines = [f"BT /F2 16 Tf 56 780 Td (Chapter {page // 20 + 1}, page {page + 1}) Tj ET", "BT /F1 11 Tf 14 TL 56 750 Td"]
        for _ in range(48):
            words = []
            while sum(len(w) + 1 for w in words) < 88:
                words.append(rng.choice(WORDS))
            lines.append(f"({' '.join(words)}) '")
        lines.append("ET")
        lines.append(f"BT /F1 9 Tf 290 30 Td ({page + 1}) Tj ET")
        contents.append({"stream": writer.stream("\n".join(lines).encode("latin-1"))})
    document(path, (writer, contents), lambda _: f"<< /Font << /F1 {font} 0 R /F2 {bold} 0 R >> >>")


def scanned_page(rng, number, size=(1654, 2339)):
    """A 200 dpi color scan: off-white paper, a little shading, and lines of dark marks for text."""
    image = Image.new("RGB", size, (246, 243, 236))
    draw = ImageDraw.Draw(image)
    for y in range(0, size[1], 24):
        shade = 236 + (y * 10) // size[1]
        draw.line([(0, y), (size[0], y)], fill=(shade, shade - 3, shade - 10), width=24)
    draw.rectangle([150, 160, 1100, 230], fill=(40, 40, 48))
    y = 320
    while y < size[1] - 200:
        x = 150
        while x < size[0] - 200:
            width = rng.randint(30, 160)
            draw.rectangle([x, y, x + width, y + 26], fill=(rng.randint(20, 70),) * 3)
            x += width + rng.randint(14, 30)
        y += 52 if rng.random() > 0.08 else 110
    draw.text((size[0] // 2, size[1] - 120), str(number), fill=(30, 30, 30))
    image = image.filter(ImageFilter.GaussianBlur(1.2))
    data = io.BytesIO()
    image.save(data, "JPEG", quality=80, optimize=False, progressive=False)
    return size, data.getvalue()


def scan_document(path, pages=10):
    rng = random.Random(10)
    writer = PdfWriter()
    contents = []
    for page in range(pages):
        (width, height), jpeg = scanned_page(rng, page + 1)
        image = writer.stream(
            jpeg,
            f"/Type /XObject /Subtype /Image /Width {width} /Height {height} /ColorSpace /DeviceRGB "
            f"/BitsPerComponent 8 /Filter /DCTDecode ",
            compress=False,
        )
        stream = writer.stream(f"q {A4[0]} 0 0 {A4[1]} 0 0 cm /Im0 Do Q".encode("latin-1"))
        contents.append({"stream": stream, "image": image})
    document(path, (writer, contents), lambda content: f"<< /XObject << /Im0 {content['image']} 0 R >> >>")


def vector_document(path, pages=3, paths_per_page=5000):
    rng = random.Random(3)
    writer = PdfWriter()
    contents = []
    for _ in range(pages):
        ops = ["1 J 1 j"]
        # Filled areas first, like land use on a map, then many thin curves, like roads and contour lines.
        for _ in range(400):
            x, y = rng.uniform(0, A4[0]), rng.uniform(0, A4[1])
            points = [(x + rng.uniform(-60, 60), y + rng.uniform(-60, 60)) for _ in range(6)]
            ops.append(f"{rng.random():.3f} {rng.random():.3f} {rng.random():.3f} rg")
            ops.append(f"{points[0][0]:.2f} {points[0][1]:.2f} m " + " ".join(f"{px:.2f} {py:.2f} l" for px, py in points[1:]) + " h f")
        for _ in range(paths_per_page):
            x, y = rng.uniform(0, A4[0]), rng.uniform(0, A4[1])
            c = [x + rng.uniform(-40, 40) for _ in range(3)], [y + rng.uniform(-40, 40) for _ in range(3)]
            ops.append(f"{rng.random():.3f} {rng.random():.3f} {rng.random():.3f} RG {rng.uniform(0.2, 2):.2f} w")
            ops.append(f"{x:.2f} {y:.2f} m {c[0][0]:.2f} {c[1][0]:.2f} {c[0][1]:.2f} {c[1][1]:.2f} {c[0][2]:.2f} {c[1][2]:.2f} c S")
        contents.append({"stream": writer.stream("\n".join(ops).encode("latin-1"))})
    document(path, (writer, contents), lambda _: "<< >>")


def main():
    if len(sys.argv) != 2:
        sys.exit("usage: make_documents.py OUTPUT_DIR")
    out = Path(sys.argv[1])
    out.mkdir(parents=True, exist_ok=True)
    text_document(out / "text-1000.pdf")
    scan_document(out / "scan-10.pdf")
    vector_document(out / "vector-3.pdf")


if __name__ == "__main__":
    sys.dont_write_bytecode = True
    main()
