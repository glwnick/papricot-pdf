#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 The Papricot Authors
# SPDX-License-Identifier: AGPL-3.0-or-later
"""Writes compressing.pdf, the document of the contract for compressing, to the folder given as the only argument
(CompressingDocument in :core:testing describes it).

Three pages (A4). The first has text in a font of 190 letters that is in the file whole, once as a simple font and once as a
composite one with CFF outlines, and letters only a pattern, a soft mask and a hidden layer show. The second has pictures with
far more pixels than they need: a photo as a JPEG, twice in the file, as a JPEG 2000 and packed without loss, one with a soft
mask, and a drawing with a color that stands for nothing. The third is a scan of a letter in two colors. No object is used by
nothing but the one that says "Unused".

    python3 tools/fixtures/make_compressing.py core/testing/src/main/assets/papricot-fixtures

Needs fontTools, numpy and Pillow with JPEG 2000. Other versions of them may write other bytes.
"""

import io
import math
import random
import sys
import zlib
from pathlib import Path

import numpy
from fontTools.fontBuilder import FontBuilder
from fontTools.pens.t2CharStringPen import T2CharStringPen
from fontTools.pens.ttGlyphPen import TTGlyphPen
from PIL import Image

FIRST, LAST = 32, 126
WIDTH, HEIGHT = 480, 360
SCAN_WIDTH, SCAN_HEIGHT = 1654, 2339


def outline(code):
    """A star of its own for each letter, so that any two mixed up show."""
    turn = random.Random(code)
    count = 40
    return [(round(300 + turn.randint(120, 280) * math.cos(-2 * math.pi * i / count)),
             round(350 + turn.randint(120, 340) * math.sin(-2 * math.pi * i / count))) for i in range(count)]


def draw(pen, code):
    points = outline(code)
    pen.moveTo(points[0])
    for point in points[1:]:
        pen.lineTo(point)
    pen.closePath()


def font(cff):
    codes = list(range(FIRST, LAST + 1)) + list(range(0x400, 0x45F))
    names = {code: "u%04X" % code for code in codes}
    builder = FontBuilder(1000, isTTF=not cff)
    builder.setupGlyphOrder([".notdef"] + list(names.values()))
    builder.setupCharacterMap({code: name for code, name in names.items()})
    glyphs = {}
    for code, name in [(0, ".notdef")] + list(names.items()):
        pen = T2CharStringPen(600, None) if cff else TTGlyphPen(None)
        if code != 32:
            draw(pen, code)
        glyphs[name] = pen.getCharString() if cff else pen.glyph()
    if cff:
        builder.setupCFF("Stars", {"FullName": "Stars"}, glyphs, {})
    else:
        builder.setupGlyf(glyphs)
    builder.setupHorizontalMetrics({name: (600, 0) for name in glyphs})
    builder.setupHorizontalHeader(ascent=800, descent=-200)
    builder.setupNameTable({"familyName": "Stars", "styleName": "Regular"})
    builder.setupOS2()
    builder.setupPost(keepGlyphNames=False)
    builder.font["head"].created = builder.font["head"].modified = 0
    builder.font.recalcTimestamp = False
    if cff:
        return builder.font.getTableData("CFF ")
    out = io.BytesIO()
    builder.save(out)
    return out.getvalue()


def gid(code):
    return code - FIRST + 1


def photo():
    y, x = numpy.mgrid[0:HEIGHT, 0:WIDTH].astype(float)
    noise = numpy.random.default_rng(1).normal(0, 1.5, (HEIGHT, WIDTH, 1))
    waves = numpy.stack([
        128 + 90 * numpy.sin(x / 36) * numpy.cos(y / 28),
        128 + 80 * numpy.sin((x + y) / 44),
        128 + 90 * numpy.cos(x / 24 - y / 52),
    ], axis=2)
    return Image.fromarray(numpy.clip(waves + noise, 0, 255).astype(numpy.uint8))


def scan():
    """Lines of small shapes as a letter has them, 200 to the inch."""
    turn = random.Random(3)
    bits = numpy.ones((SCAN_HEIGHT, SCAN_WIDTH), dtype=numpy.uint8)
    for line in range(200, SCAN_HEIGHT - 200, 60):
        at = 200
        while at < SCAN_WIDTH - 200:
            width = turn.randint(6, 24)
            for row in range(26):
                left = at + turn.randint(0, 2)
                bits[line + row, left:left + max(2, width - turn.randint(0, 8))] = 0
            at += width + turn.randint(4, 20)
    return numpy.packbits(bits, axis=1).tobytes()


def stream(entries, data, pack=False):
    if pack:
        data = zlib.compress(data, 1)
        entries += " /Filter /FlateDecode"
    return ("<< %s /Length %d >>\nstream\n" % (entries, len(data))).encode("latin-1") + data + b"\nendstream"


def image(entries, data, pack=False, width=WIDTH, height=HEIGHT):
    return stream("/Type /XObject /Subtype /Image /Width %d /Height %d %s" % (width, height, entries), data, pack)


def to_unicode():
    pairs = "\n".join("<%04X> <%04X>" % (gid(code), code) for code in range(FIRST, LAST + 1))
    return stream("", (
        "/CIDInit /ProcSet findresource begin 12 dict begin begincmap /CMapName /Stars def /CMapType 2 def\n"
        "1 begincodespacerange <0000> <FFFF> endcodespacerange\n%d beginbfchar\n%s\nendbfchar\nendcmap end end\n"
        % (LAST - FIRST + 1, pairs)).encode())


def glyphs(text):
    return "<%s>" % "".join("%04X" % gid(ord(letter)) for letter in text)


def objects():
    picture = photo()
    jpeg, jpx = io.BytesIO(), io.BytesIO()
    picture.save(jpeg, "JPEG", quality=95)
    picture.save(jpx, "JPEG2000", quality_mode="rates", quality_layers=[6])
    small = picture.resize((WIDTH // 2, HEIGHT // 2))
    ramp = bytes(min(255, x * 512 // WIDTH) for x in range(WIDTH // 2)) * (HEIGHT // 2)
    drawing = bytes((x // 20 + y // 20) % 4 for y in range(150) for x in range(200))
    rgb = "/ColorSpace /DeviceRGB /BitsPerComponent 8"
    descriptor = "<< /Type /FontDescriptor /FontName /Stars /Flags %d /FontBBox [0 -200 600 800] /ItalicAngle 0 /Ascent 800" \
                 " /Descent -200 /CapHeight 700 /StemV 80 %s >>"
    fonts = "/Font << /F1 10 0 R /F2 13 0 R >>"
    page = "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 595 842] /Contents %d 0 R /Resources << %s >> >>"
    truetype = font(cff=False)
    first = (
        "BT /F1 24 Tf 72 760 Td (Simple text 123) Tj ET\n"
        "BT /F2 24 Tf 72 700 Td %s Tj ET\n"
        "/Pattern cs /Tiles scn 72 560 300 100 re f\n"
        "q /Masked gs 0.2 0.4 0.8 rg 72 440 300 80 re f Q\n"
        "/OC /Off BDC BT /F1 24 Tf 0 g 72 400 Td (Zz) Tj ET EMC\n" % glyphs("Composite text"))
    second = (
        "q 86.4 0 0 64.8 72 620 cm /Photo Do Q q 86.4 0 0 64.8 307 620 cm /Again Do Q\n"
        "q 86.4 0 0 64.8 72 440 cm /Jpx Do Q q 86.4 0 0 64.8 307 440 cm /Exact Do Q\n"
        "0.9 g 72 260 86.4 64.8 re f q 86.4 0 0 64.8 72 260 cm /Soft Do Q q 86.4 0 0 64.8 307 260 cm /Drawing Do Q\n")
    return {
        1: "<< /Type /Catalog /Pages 2 0 R /OCProperties << /OCGs [40 0 R] /D << /OFF [40 0 R] >> >> >>",
        2: "<< /Type /Pages /Kids [3 0 R 4 0 R 5 0 R] /Count 3 >>",
        3: page % (6, fonts + " /Pattern << /Tiles 20 0 R >> /ExtGState << /Masked << /SMask << /S /Luminosity /G 21 0 R >> >> >>"
                   " /Properties << /Off 40 0 R >>"),
        4: page % (7, "/XObject << /Photo 30 0 R /Again 31 0 R /Jpx 32 0 R /Exact 33 0 R /Soft 34 0 R /Drawing 36 0 R >>"),
        5: page % (8, "/XObject << /Scan 37 0 R >>"),
        6: stream("", first.encode()),
        7: stream("", second.encode()),
        8: stream("", b"q 595 0 0 842 0 0 cm /Scan Do Q\n"),
        10: "<< /Type /Font /Subtype /TrueType /BaseFont /Stars /FirstChar 32 /LastChar 126 /Widths [%s] /FontDescriptor 11 0 R"
            " /Encoding /WinAnsiEncoding >>" % " ".join(["600"] * 95),
        11: descriptor % (32, "/FontFile2 12 0 R"),
        12: stream("/Length1 %d" % len(truetype), truetype, pack=True),
        13: "<< /Type /Font /Subtype /Type0 /BaseFont /Stars /Encoding /Identity-H /DescendantFonts [14 0 R] /ToUnicode 17 0 R >>",
        14: "<< /Type /Font /Subtype /CIDFontType0 /BaseFont /Stars /CIDSystemInfo << /Registry (Adobe) /Ordering (Identity)"
            " /Supplement 0 >> /DW 600 /FontDescriptor 15 0 R >>",
        15: descriptor % (4, "/FontFile3 16 0 R"),
        16: stream("/Subtype /CIDFontType0C", font(cff=True), pack=True),
        17: to_unicode(),
        20: stream("/Type /Pattern /PatternType 1 /PaintType 1 /TilingType 1 /BBox [0 0 50 50] /XStep 50 /YStep 50"
                   " /Resources << %s >>" % fonts, b"BT /F1 30 Tf 5 10 Td (Q) Tj ET"),
        21: stream("/Type /XObject /Subtype /Form /BBox [0 0 595 842] /Group << /S /Transparency /CS /DeviceGray >>"
                   " /Resources << %s >>" % fonts, ("BT /F2 60 Tf 1 g 80 460 Td %s Tj ET" % glyphs("WXY")).encode()),
        30: image(rgb + " /Filter /DCTDecode", jpeg.getvalue()),
        31: image(rgb + " /Filter /DCTDecode", jpeg.getvalue()),
        32: image("/Filter /JPXDecode", jpx.getvalue()),
        33: image(rgb, picture.tobytes(), pack=True),
        34: image(rgb + " /SMask 35 0 R", small.tobytes(), pack=True, width=WIDTH // 2, height=HEIGHT // 2),
        35: image("/ColorSpace /DeviceGray /BitsPerComponent 8", ramp, width=WIDTH // 2, height=HEIGHT // 2),
        36: image("/ColorSpace [/Indexed /DeviceRGB 3 <FF0000 00FF00 0000FF FFFF00>] /BitsPerComponent 8 /Mask [2 2]", drawing,
                  width=200, height=150),
        37: image("/ColorSpace /DeviceGray /BitsPerComponent 1", scan(), pack=True, width=SCAN_WIDTH, height=SCAN_HEIGHT),
        40: "<< /Type /OCG /Name (Off) >>",
        50: "<< /Note (Unused) >>",
    }


def main():
    out = bytearray(b"%PDF-1.7\n%\xe2\xe3\xcf\xd3\n")
    places = {}
    made = objects()
    for number, body in sorted(made.items()):
        places[number] = len(out)
        out += b"%d 0 obj\n" % number + (body.encode("latin-1") if isinstance(body, str) else body) + b"\nendobj\n"
    start = len(out)
    size = max(places) + 1
    out += b"xref\n0 1\n0000000000 65535 f \n"
    for number in sorted(places):
        out += b"%d 1\n%010d 00000 n \n" % (number, places[number])
    out += b"trailer\n<< /Size %d /Root 1 0 R >>\nstartxref\n%d\n%%%%EOF\n" % (size, start)
    Path(sys.argv[1], "compressing.pdf").write_bytes(out)


if __name__ == "__main__":
    main()
