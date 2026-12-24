#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 The Papricot Authors
# SPDX-License-Identifier: AGPL-3.0-or-later
"""Writes the PDFs the benchmarks open, into the directory given as the only argument.

Each document stands for a kind of file people open, and stresses a different part of the engine:

- text-1000.pdf: a 1,000-page text document (a book or long report): parsing a large file, text layout, fonts.
- scan-10.pdf: ten scanned pages as full-page JPEG images (a phone or office scan): image decoding and scaling.
- vector-3.pdf: three dense vector drawings (a map or technical drawing): the rasterizer.
- annotated-100.pdf: a hundred text pages, the tenth with 10,000 annotations (a heavily reviewed page): reading,
  drawing and scrolling past many annotations.
- form-10.pdf: ten pages of 60 labelled text fields each (a dense tax or benefits form): filling in a field among
  many.
- form-100.pdf: the same with a hundred pages, 6,000 fields, the last one a calculated total (a security questionnaire):
  a form of thousands of fields.
- expenses-4.pdf: four pages of 25 expenses each, whose amounts, page totals and grand total 105 scripts calculate (a
  travel claim): filling in a field that others are calculated from.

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


def text_pages(writer, rng, pages):
    """Content streams of [pages] pages of text, a heading and 48 lines of words each, and their resources."""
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
    return contents, f"<< /Font << /F1 {font} 0 R /F2 {bold} 0 R >> >>"


def text_document(path, pages=1000):
    writer = PdfWriter()
    contents, resources = text_pages(writer, random.Random(1000), pages)
    document(path, (writer, contents), lambda _: resources)


def annotation(writer, rng, page_number, index, kind, cell):
    """Annotation [index] in [cell] (x, y, width, height), of [kind] 0 to 3, with its own appearance stream."""
    x, y, w, h = cell
    color = f"{rng.random():.3f} {rng.random():.3f} {rng.random():.3f}"
    if kind == 0:
        # Ink: a short stroke, as a pen leaves.
        points = [(x + w * i / 3, y + rng.uniform(0, h)) for i in range(4)]
        line = " ".join(f"{px:.2f} {py:.2f}" for px, py in points)
        drawing = f"{color} RG 1 w 1 J 1 j {points[0][0]:.2f} {points[0][1]:.2f} m " + " ".join(
            f"{px:.2f} {py:.2f} l" for px, py in points[1:]) + " S"
        extra = f"/Subtype /Ink /InkList [[{line}]] /BS << /W 1 >>"
    elif kind == 1:
        drawing = f"{color} RG 0.8 w {x + 0.4:.2f} {y + 0.4:.2f} {w - 0.8:.2f} {h - 0.8:.2f} re S"
        extra = "/Subtype /Square /BS << /W 0.8 >>"
    elif kind == 2:
        drawing = f"/G0 gs {color} rg {x:.2f} {y:.2f} {w:.2f} {h:.2f} re f"
        quad = f"{x:.2f} {y + h:.2f} {x + w:.2f} {y + h:.2f} {x:.2f} {y:.2f} {x + w:.2f} {y:.2f}"
        extra = f"/Subtype /Highlight /QuadPoints [{quad}]"
    else:
        drawing = f"{color} rg {x:.2f} {y:.2f} {w:.2f} {h:.2f} re f 0 g {x + 1:.2f} {y + h / 2:.2f} m {x + w - 1:.2f} {y + h / 2:.2f} l S"
        extra = f"/Subtype /Text /Name /Comment /Contents (Note {index + 1})"
    rect = f"{x:.2f} {y:.2f} {x + w:.2f} {y + h:.2f}"
    resources = "/Resources << /ExtGState << /G0 << /BM /Multiply >> >> >> " if kind == 2 else ""
    appearance = writer.stream(drawing.encode("latin-1"), f"/Type /XObject /Subtype /Form /BBox [{rect}] {resources}")
    return writer.add(
        f"<< /Type /Annot {extra} /Rect [{rect}] /C [{color}] /P {page_number} 0 R /F 4 /T (Reviewer {index % 7 + 1}) "
        f"/M (D:20261201120000Z) /AP << /N {appearance} 0 R >> >>"
    )


def annotated_document(path, pages=100, annotated_page=9, count=10_000):
    rng = random.Random(20)
    writer = PdfWriter()
    contents, resources = text_pages(writer, rng, pages)
    pages_number = writer.reserve()
    kids = [writer.reserve() for _ in range(pages)]
    # A grid of 100 by 100 cells over the page, one annotation in each.
    columns = 100
    width, height = A4[0] / columns, A4[1] / (count // columns)
    annotations = [
        annotation(
            writer, rng, kids[annotated_page], index, (index + index // columns) % 4,
            (index % columns * width, index // columns * height, width, height),
        )
        for index in range(count)
    ]
    for page, kid in enumerate(kids):
        annots = f"/Annots [{' '.join(f'{a} 0 R' for a in annotations)}] " if page == annotated_page else ""
        writer.set(kid, (
            f"<< /Type /Page /Parent {pages_number} 0 R /MediaBox [0 0 {A4[0]} {A4[1]}] "
            f"/Resources {resources} /Contents {contents[page]['stream']} 0 R {annots}>>"
        ))
    writer.set(pages_number, f"<< /Type /Pages /Count {pages} /Kids [{' '.join(f'{k} 0 R' for k in kids)}] >>")
    catalog = writer.add(f"<< /Type /Catalog /Pages {pages_number} 0 R >>")
    writer.write(path, pages_number, catalog)


def form_document(path, pages=10, rows=30, columns=2, with_total=False):
    """
    [pages] pages of [rows] by [columns] one-line text fields, each under a small printed label and named after it
    ("Line 1" to "Line 600", /TU as forms label them), empty, as a form looks before it is filled in. [with_total] makes
    the last field the sum of the first page's, so that filling in any field calculates.
    """
    writer = PdfWriter()
    font = writer.add("<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>")
    pages_number = writer.reserve()
    kids, fields = [], []
    left, gap, top, row = 56, 23, 790, 24
    width = (A4[0] - 2 * left - (columns - 1) * gap) / columns
    for page in range(pages):
        kid = writer.reserve()
        kids.append(kid)
        labels, widgets = [], []
        for index in range(rows * columns):
            number = page * rows * columns + index + 1
            x, y = left + index % columns * (width + gap), top - (index // columns + 1) * row
            labels.append(f"BT /F1 6 Tf {x:.2f} {y + 15:.2f} Td (Line {number}) Tj ET")
            labels.append(f"{x:.2f} {y:.2f} {width:.2f} 14 re S")
            total = ""
            if with_total and number == pages * rows * columns:
                summed = ", ".join(f'"f{line + 1}"' for line in range(rows * columns))
                total = f'/Ff 1 /AA << /C << /S /JavaScript /JS (AFSimple_Calculate\\("SUM", new Array\\({summed}\\)\\);) >> >> '
            widgets.append(writer.add(
                f"<< /Type /Annot /Subtype /Widget /FT /Tx /T (f{number}) /TU (Line {number}) /DA (/Helv 9 Tf 0 g) {total}"
                f"/Rect [{x:.2f} {y:.2f} {x + width:.2f} {y + 14:.2f}] /F 4 /P {kid} 0 R >>"
            ))
        fields += widgets
        content = writer.stream(("0.5 w 0.4 G\n" + "\n".join(labels)).encode("latin-1"))
        writer.set(kid, (
            f"<< /Type /Page /Parent {pages_number} 0 R /MediaBox [0 0 {A4[0]} {A4[1]}] "
            f"/Resources << /Font << /F1 {font} 0 R >> >> /Contents {content} 0 R "
            f"/Annots [{' '.join(f'{w} 0 R' for w in widgets)}] >>"
        ))
    writer.set(pages_number, f"<< /Type /Pages /Count {pages} /Kids [{' '.join(f'{k} 0 R' for k in kids)}] >>")
    order = f"/CO [{fields[-1]} 0 R] " if with_total else ""
    catalog = writer.add(
        f"<< /Type /Catalog /Pages {pages_number} 0 R /AcroForm << /Fields [{' '.join(f'{f} 0 R' for f in fields)}] {order}"
        f"/DA (/Helv 0 Tf 0 g) /DR << /Font << /Helv {font} 0 R >> >> >> >>"
    )
    writer.write(path, pages_number, catalog)


def expense_form(path, pages=4, rows=25):
    """
    [pages] pages of [rows] expenses: a quantity and a rate to fill in, and an amount calculated from them; each page has
    its total, and the last one the grand total. Numbers are checked and formatted by scripts, as in forms made with
    Acrobat, and the scripts of all amounts and totals run in turn (/CO) whenever a number is filled in.
    """
    writer = PdfWriter()
    font = writer.add("<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>")
    pages_number = writer.reserve()
    kids, fields, amounts, totals = [], [], [], []
    number_scripts = "/K << /S /JavaScript /JS (AFNumber_Keystroke\\(2, 0, 0, 0, \"\", true\\);) >> " \
        "/F << /S /JavaScript /JS (AFNumber_Format\\(2, 0, 0, 0, \"\", true\\);) >>"

    def field(kid, name, label, place, calculation=None):
        script = f" /C << /S /JavaScript /JS (AFSimple_Calculate\\({calculation}\\);) >>" if calculation else ""
        x, y, width = place
        return writer.add(
            f"<< /Type /Annot /Subtype /Widget /FT /Tx /T ({name}) /TU ({label}) /DA (/Helv 9 Tf 0 g) /Q 2 "
            f"/Rect [{x} {y} {x + width} {y + 14}] /F 4 /Ff {1 if calculation else 0} /P {kid} 0 R /AA << {number_scripts}{script} >> >>"
        )

    for page in range(pages):
        kid = writer.reserve()
        kids.append(kid)
        labels, widgets = [], []
        for row in range(rows):
            number, y = page * rows + row + 1, 760 - row * 24
            labels.append(f"BT /F1 9 Tf 56 {y + 4} Td (Expense {number}) Tj ET")
            widgets.append(field(kid, f"q{number}", f"Quantity {number}", (200, y, 80)))
            widgets.append(field(kid, f"r{number}", f"Rate {number}", (300, y, 80)))
            amounts.append(field(kid, f"a{number}", f"Amount {number}", (400, y, 120), f'"PRD", new Array\\("q{number}", "r{number}"\\)'))
            widgets.append(amounts[-1])
        of_page = ", ".join(f'"a{page * rows + row + 1}"' for row in range(rows))
        labels.append("BT /F1 9 Tf 56 104 Td (Page total) Tj ET")
        totals.append(field(kid, f"t{page + 1}", f"Total of page {page + 1}", (400, 100, 120), f'"SUM", new Array\\({of_page}\\)'))
        widgets.append(totals[-1])
        if page == pages - 1:
            of_all = ", ".join(f'"t{number + 1}"' for number in range(pages))
            labels.append("BT /F1 9 Tf 56 74 Td (Total) Tj ET")
            totals.append(field(kid, "total", "Total", (400, 70, 120), f'"SUM", new Array\\({of_all}\\)'))
            widgets.append(totals[-1])
        fields += widgets
        content = writer.stream("\n".join(labels).encode("latin-1"))
        writer.set(kid, (
            f"<< /Type /Page /Parent {pages_number} 0 R /MediaBox [0 0 {A4[0]} {A4[1]}] "
            f"/Resources << /Font << /F1 {font} 0 R >> >> /Contents {content} 0 R "
            f"/Annots [{' '.join(f'{w} 0 R' for w in widgets)}] >>"
        ))
    writer.set(pages_number, f"<< /Type /Pages /Count {pages} /Kids [{' '.join(f'{k} 0 R' for k in kids)}] >>")
    catalog = writer.add(
        f"<< /Type /Catalog /Pages {pages_number} 0 R /AcroForm << /Fields [{' '.join(f'{f} 0 R' for f in fields)}] "
        f"/CO [{' '.join(f'{f} 0 R' for f in amounts + totals)}] "
        f"/DA (/Helv 0 Tf 0 g) /DR << /Font << /Helv {font} 0 R >> >> >> >>"
    )
    writer.write(path, pages_number, catalog)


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
    annotated_document(out / "annotated-100.pdf")
    form_document(out / "form-10.pdf")
    form_document(out / "form-100.pdf", pages=100, with_total=True)
    expense_form(out / "expenses-4.pdf")


if __name__ == "__main__":
    sys.dont_write_bytecode = True
    main()
