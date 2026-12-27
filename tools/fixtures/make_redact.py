#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 The Papricot Authors
# SPDX-License-Identifier: AGPL-3.0-or-later
"""Writes redact.pdf, the document of the contract for redacting, to the folder given as the only argument
(RedactDocument in :core:testing describes it).

Four pages (A4) with redaction marks on the first three. Whatever lies under a mark says "Secret-" and how it is there; what lies
beside says "Kept-". Text is set in Courier, so where each letter is can be worked out here.

Page 1, text: in the middle of a line, turned, invisible over a picture (as in a scan read by a machine), with words that
stand for it in the content and in the document's structure, as a clip, and drawn by a Type 3 font's own content.
Page 2, what is drawn through something else: a form of its own, one in another, one that draws itself, one drawn with the
page's spacing, one page 4 shows too ("Shared-form", which stays there), a soft mask, a pattern with a single tile, and a
texture of many, which stays.
Page 3, pictures and shapes: samples in color, in two colors, with a soft mask, in the content itself; one that is all under a mark
and is listed by every page; a shape and a line half under a mark; a gradient made of a net of colors; and annotations: a
note with a reply and a pop-up, a link, and a field whose value page 4 shows too.
Page 4 has no marks. The catalog names the content of the pages for an app of its own. The document's title and its table of contents repeat a marked text.

    python3 -I tools/fixtures/make_redact.py core/testing/src/main/assets/papricot-fixtures
"""

import math
import struct
import sys
from pathlib import Path

SIZE = 12
ADVANCE = 0.6 * SIZE
OBJECTS = {}


def stream(entries, data):
    data = data.encode("latin-1") if isinstance(data, str) else data
    return ("<< %s /Length %d >>\nstream\n" % (entries, len(data))).encode("latin-1") + data + b"\nendstream"


def text(x, y, words, more=""):
    return "BT /F1 %d Tf %s %g %g Td (%s) Tj ET\n" % (SIZE, more, x, y, words)


def quad(x0, y0, x1, y1, angle=0, around=(0, 0)):
    """The corners of a mark as PDF lists them: the upper ones, then the lower ones, from left to right."""
    cos, sin = math.cos(math.radians(angle)), math.sin(math.radians(angle))
    corners = [(x0, y1), (x1, y1), (x0, y0), (x1, y0)]
    return ["%g %g" % (around[0] + x * cos - y * sin, around[1] + x * sin + y * cos) for x, y in corners]


def on_words(x, y, line, words):
    """The mark on words in a line that begins at x, y."""
    begin = x + line.index(words) * ADVANCE
    return quad(begin, y - 3, begin + len(words) * ADVANCE, y + 9)


def mark(*quads):
    points = [[float(n) for n in corner.split()] for corners in quads for corner in corners]
    left, down = min(p[0] for p in points), min(p[1] for p in points)
    right, up = max(p[0] for p in points), max(p[1] for p in points)
    return "<< /Type /Annot /Subtype /Redact /F 4 /Rect [%g %g %g %g] /QuadPoints [%s] /IC [0 0 0] >>" % (
        left, down, right, up, " ".join(corner for corners in quads for corner in corners))


# Page 1.
LINE = "Kept-before Secret-text Kept-after"
TURNED = "Kept-turned Secret-turned"
SPOKEN = "Kept-spoken Secret-spoken Kept-spoken-too"
angle = 30
cos, sin = math.cos(math.radians(angle)), math.sin(math.radians(angle))
PAGE_1 = (
    "/P << /MCID 0 >> BDC " + text(72, 780, LINE) + "EMC\n"
    + "BT /F1 12 Tf %g %g %g %g 72 600 Tm (%s) Tj ET\n" % (cos, sin, -sin, cos, TURNED)
    + "q 200 0 0 40 300 640 cm /Scan Do Q\n"
    + "BT /F1 12 Tf 3 Tr 310 655 Td (Kept-scan Secret-scan) Tj 0 Tr ET\n"
    + "/P << /MCID 1 >> BDC BT /F1 12 Tf 72 540 Td (Kept-spoken ) Tj"
    + " /Span << /ActualText (Secret-actual) >> BDC (Secret-spoken) Tj EMC"
    + " /Span << /ActualText (Kept-actual) >> BDC ( Kept-spoken-too) Tj EMC ET EMC\n"
    + "BT /F1 12 Tf 72 500 Td /Span /Words BDC (Secret-named) Tj EMC ( Kept-named) Tj ET\n"
    + "/Figure << /MCID 2 >> BDC " + text(72, 460, "Secret-figure") + "EMC\n"
    + "q BT /F1 40 Tf 7 Tr 72 400 Td (Secret) Tj ET 0 1 0 rg 60 390 300 60 re f Q\n"
    + "BT /T3 1 Tf 20 0 0 20 72 340 Tm (AB) Tj ET\n"
)
MARKS_1 = [
    mark(on_words(72, 780, LINE, "Secret-text")),
    mark(quad(TURNED.index("Secret") * ADVANCE, -3, len(TURNED) * ADVANCE, 9, angle, (72, 600))),
    mark(on_words(310, 655, "Kept-scan Secret-scan", "Secret-scan")),
    mark(on_words(72, 540, SPOKEN, "Secret-spoken"), on_words(72, 500, "Secret-named Kept-named", "Secret-named"),
         on_words(72, 460, "Secret-figure", "Secret-figure")),
    mark(quad(72, 385, 72 + 6 * 24, 440)),
    mark(quad(72, 338, 92, 360)),
]

# Page 2.
SPREAD, STRETCHED = 3, 80
WIDER = (ADVANCE + SPREAD) * STRETCHED / 100
PAGE_2 = (
    text(72, 780, "Kept-page-two")
    + "q 1 0 0 1 72 700 cm /Shared Do Q\nq 1 0 0 1 72 640 cm /Own Do Q\nq 1 0 0 1 72 580 cm /Itself Do Q\n"
    + "q 1 0 0 1 72 465 cm %g Tc %g Tz /Spread Do Q\n" % (SPREAD, STRETCHED)
    + "q 1 0 0 1 72 500 cm /Masked gs 0 0 1 rg 0 0 300 40 re f Q\n"
    + "q /Pattern cs /Tile scn 72 400 300 60 re f Q\n"
    + "q /Pattern cs /Texture scn 72 300 300 60 re f Q\n"
)
MARKS_2 = [
    mark(on_words(72, 710, "Kept-form Shared-form", "Shared-form")),
    mark(on_words(72, 650, "Kept-own Secret-own", "Secret-own"), on_words(72, 630, "Kept-inner Secret-inner", "Secret-inner")),
    mark(on_words(72, 590, "Kept-itself Secret-itself", "Secret-itself")),
    mark(quad(72 + len("Kept-spread ") * WIDER, 472, 72 + len("Kept-spread Secret-spread") * WIDER, 484)),
    mark(on_words(72, 510, "Kept-mask Secret-mask", "Secret-mask")),
    mark(on_words(82, 420, "Kept-tile Secret-tile", "Secret-tile")),
    mark(quad(150, 310, 200, 340)),
]
FORM = "/Type /XObject /Subtype /Form /BBox [0 -40 400 40] /Resources 6 0 R"

# Page 3. A picture 16 samples wide and high, in color, whose lower half is marked; its rows go from the top down.
WIDE, HIGH = 48, 16


def samples(row_length, kept, secret):
    row = lambda words: words.encode().ljust(row_length, b".")[:row_length]
    return b"".join([row(kept)] * (HIGH // 2) + [row(secret)] * (HIGH // 2))


COLORS = samples(WIDE * 3, "Kept-colors", "Secret-colors")
BITS = samples(WIDE // 8, "Kept-b", "Secret")
ALPHA = samples(WIDE, "Kept-alpha", "Secret-alpha")
INLINE = samples(WIDE, "Kept-inline", "Secret-inline")
HIDDEN = samples(WIDE * 3, "Secret-whole", "Secret-whole")
PICTURE = "/Type /XObject /Subtype /Image /Width %d /Height %d" % (WIDE, HIGH)
# Triangles, each corner with a flag, two bytes for each coordinate and three for its color.
MESH = b"".join(struct.pack(">BHH", 0, x, y) + color for x, y, color in [
    (0, 0, b"Sec"), (65535, 0, b"ret"), (0, 65535, b"-me"), (65535, 0, b"shS"), (0, 65535, b"ecr"), (65535, 65535, b"et-")])
PAGE_3 = (
    text(72, 780, "Kept-page-three").encode()
    + b"q 144 0 0 48 72 700 cm /Colors Do Q\nq 144 0 0 48 252 700 cm /Bits Do Q\nq 144 0 0 48 432 700 cm /Alpha Do Q\n"
    + b"q 144 0 0 48 72 630 cm BI /W %d /H %d /BPC 8 /CS /G ID " % (WIDE, HIGH) + INLINE + b" EI Q\n"
    + b"q 144 0 0 48 252 630 cm /Whole Do Q\n"
    + b"0.5 g 72 560 m 100.25 600.5 l 150 560 l 181.37 591.73 l 200 560 l h f\n"
    + b"0 G 2 w 250 580 m 300 580 l 371.37 581.73 l S 0 g\n"
    + b"q 432 560 100 40 re W n /Mesh sh Q\n"
)
MARKS_3 = [
    mark(quad(70, 698, 218, 724), quad(250, 698, 398, 724), quad(430, 698, 578, 724), quad(70, 628, 218, 654)),
    mark(quad(250, 628, 398, 680)),
    mark(quad(160, 555, 210, 605), quad(330, 570, 380, 590), quad(500, 580, 540, 610)),
    mark(quad(72, 500, 92, 520), quad(120, 500, 220, 512), quad(250, 500, 350, 520)),
]

OBJECTS.update({
    1: "<< /Type /Catalog /Pages 2 0 R /AcroForm << /Fields [40 0 R] /DA (/F1 0 Tf 0 g) /DR << /Font << /F1 10 0 R >> >> >>"
       " /Outlines 60 0 R /MarkInfo << /Marked true >> /StructTreeRoot 50 0 R /AnApp_Origins [17 0 R 18 0 R 16 0 R] >>",
    2: "<< /Type /Pages /Kids [3 0 R 4 0 R 5 0 R 9 0 R] /Count 4 /MediaBox [0 0 595 842] /Resources 6 0 R >>",
    6: "<< /Font << /F1 10 0 R /T3 11 0 R >> /XObject << /Scan 20 0 R /Colors 21 0 R /Bits 22 0 R /Alpha 23 0 R /Whole 25 0 R"
       " /Shared 26 0 R /Own 27 0 R /Itself 29 0 R /Spread 34 0 R >> /Properties << /Words 12 0 R >>"
       " /ExtGState << /Masked << /SMask << /Type /Mask /S /Luminosity /G 30 0 R >> >> >>"
       " /Pattern << /Tile 31 0 R /Texture 32 0 R >> /Shading << /Mesh 33 0 R >> >>",
    9: "<< /Type /Page /Parent 2 0 R /Contents 16 0 R /Annots [42 0 R] >>",
    10: "<< /Type /Font /Subtype /Type1 /BaseFont /Courier >>",
    11: "<< /Type /Font /Subtype /Type3 /Name /T3 /FontBBox [0 0 1 1] /FontMatrix [1 0 0 1 0 0] /FirstChar 65 /LastChar 66"
        " /Widths [1 1] /Encoding << /Type /Encoding /Differences [65 /secret /kept] >> /CharProcs << /secret 13 0 R /kept 14 0 R >>"
        " /Resources << /Font << /F1 10 0 R >> >> >>",
    12: "<< /ActualText (Secret-named-words) >>",
    13: stream("", "1 0 d0 BT /F1 0.1 Tf 0 0.4 Td (Secret-letter) Tj ET 0 0 0.9 0.2 re f"),
    14: stream("", "1 0 d0 BT /F1 0.1 Tf 0 0.4 Td (Kept-letter) Tj ET 0 0 0.9 0.2 re f"),
    15: "<< /Title (Report on Secret-text) >>",
    16: stream("", text(72, 780, "Kept-page-four") + "q 1 0 0 1 72 700 cm /Shared Do Q\n"),
    20: stream("/Type /XObject /Subtype /Image /Width 2 /Height 1 /BitsPerComponent 8 /ColorSpace /DeviceGray", b"\xf0\xe0"),
    21: stream(PICTURE + " /BitsPerComponent 8 /ColorSpace /DeviceRGB", COLORS),
    22: stream(PICTURE + " /BitsPerComponent 1 /ColorSpace /DeviceGray", BITS),
    23: stream(PICTURE + " /BitsPerComponent 8 /ColorSpace /DeviceRGB /SMask 24 0 R", COLORS.replace(b"colors", b"masked")),
    24: stream(PICTURE + " /BitsPerComponent 8 /ColorSpace /DeviceGray", ALPHA),
    25: stream(PICTURE + " /BitsPerComponent 8 /ColorSpace /DeviceRGB", HIDDEN),
    26: stream(FORM, text(0, 10, "Kept-form Shared-form")),
    27: stream(FORM + " /PieceInfo << /AnApp << /LastModified (D:20260101) /Private (Secret-own-original) >> >>",
               text(0, 10, "Kept-own Secret-own") + "/Inner Do\n").replace(
                   b"/Resources 6 0 R", b"/Resources << /Font << /F1 10 0 R >> /XObject << /Inner 28 0 R >> >>"),
    28: stream(FORM, text(0, -10, "Kept-inner Secret-inner")),
    29: stream(FORM, text(0, 10, "Kept-itself Secret-itself") + "/Itself Do\n"),
    30: stream(FORM + " /Group << /S /Transparency /CS /DeviceGray >>", "1 g " + text(0, 10, "Kept-mask Secret-mask")),
    31: stream("/Type /Pattern /PatternType 1 /PaintType 1 /TilingType 1 /BBox [0 0 595 842] /XStep 595 /YStep 842 /Resources 6 0 R",
               "0.9 g 72 400 300 60 re f 0 g " + text(82, 420, "Kept-tile Secret-tile")),
    32: stream("/Type /Pattern /PatternType 1 /PaintType 1 /TilingType 1 /BBox [0 0 10 10] /XStep 10 /YStep 10 /Resources 6 0 R",
               "0.6 g 0 0 4.25 4.25 re f"),
    33: stream("/ShadingType 4 /ColorSpace /DeviceRGB /BitsPerCoordinate 16 /BitsPerComponent 8 /BitsPerFlag 8"
               " /Decode [432 532 560 600 0 1 0 1 0 1]", MESH),
    34: stream(FORM, text(0, 10, "Kept-spread Secret-spread")),
    40: "<< /FT /Tx /T (name) /V (Secret-value) /DA (/F1 12 Tf 0 g) /Kids [41 0 R 42 0 R] >>",
    41: "<< /Type /Annot /Subtype /Widget /Parent 40 0 R /Rect [250 500 350 520] /P 5 0 R /F 4 /AP << /N 43 0 R >> >>",
    42: "<< /Type /Annot /Subtype /Widget /Parent 40 0 R /Rect [250 500 350 520] /P 9 0 R /F 4 /AP << /N 43 0 R >> >>",
    43: stream("/Type /XObject /Subtype /Form /BBox [0 0 100 20] /Resources << /Font << /F1 10 0 R >> >>",
               "/Tx BMC BT /F1 12 Tf 0 g 2 5 Td (Secret-value) Tj ET EMC"),
    44: "<< /Type /Annot /Subtype /Text /Rect [72 500 92 520] /Contents (Secret-note) /T (Somebody) /Popup 46 0 R >>",
    45: "<< /Type /Annot /Subtype /Text /Rect [300 440 320 460] /Contents (Secret-reply) /T (Somebody) /IRT 44 0 R >>",
    46: "<< /Type /Annot /Subtype /Popup /Rect [400 440 500 500] /Parent 44 0 R >>",
    47: "<< /Type /Annot /Subtype /Link /Rect [120 500 220 512] /Border [0 0 0] /A << /S /URI /URI (https://example.org/Secret-address) >> >>",
    48: "<< /Type /Annot /Subtype /Ink /Rect [150 400 400 620] /C [1 0 0] /InkList [[150 400 400 400 400 620]] /Contents (Kept-ink)"
        " /AP << /N 49 0 R >> >>",
    49: stream("/Type /XObject /Subtype /Form /BBox [150 400 400 620]", "1 0 0 RG 2 w 150 401 m 399 401 l 399 620 l S"),
    50: "<< /Type /StructTreeRoot /K 51 0 R /ParentTree << /Nums [0 [52 0 R 53 0 R 54 0 R]] >> /ParentTreeNextKey 1 >>",
    51: "<< /Type /StructElem /S /Document /P 50 0 R /K [52 0 R 53 0 R 54 0 R] >>",
    52: "<< /Type /StructElem /S /P /P 51 0 R /Pg 3 0 R /K 0 /ActualText (Kept-before Secret-described Kept-after) >>",
    53: "<< /Type /StructElem /S /P /P 51 0 R /Pg 3 0 R /K 1 >>",
    54: "<< /Type /StructElem /S /Figure /P 51 0 R /Pg 3 0 R /K 2 /Alt (Secret-description) >>",
    60: "<< /Type /Outlines /First 61 0 R /Last 62 0 R /Count 2 >>",
    61: "<< /Title (About Secret-text) /Parent 60 0 R /Next 62 0 R /Dest [3 0 R /Fit] >>",
    62: "<< /Title (Kept-title) /Parent 60 0 R /Prev 61 0 R /Dest [4 0 R /Fit] >>",
})


def add_page(number, contents, content_number, marks, more=""):
    first = max(OBJECTS) + 1
    for place, one in enumerate(marks):
        OBJECTS[first + place] = one
    listed = " ".join("%d 0 R" % (first + place) for place in range(len(marks)))
    OBJECTS[content_number] = stream("", contents)
    OBJECTS[number] = "<< /Type /Page /Parent 2 0 R /Contents %d 0 R /Annots [%s]%s >>" % (
        content_number, (more + " " + listed).strip(), " /StructParents 0 /PieceInfo << /AnApp << /LastModified (D:20260101)"
        " /Private (Secret-page-original) >> >>" if number == 3 else "")


def main():
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    add_page(3, PAGE_1, 17, MARKS_1)
    add_page(4, PAGE_2, 18, MARKS_2)
    add_page(5, PAGE_3, 19, MARKS_3, "41 0 R 44 0 R 45 0 R 46 0 R 47 0 R 48 0 R")
    out = bytearray(b"%PDF-1.7\n%\xe2\xe3\xcf\xd3\n")
    offsets = {}
    for number in sorted(OBJECTS):
        offsets[number] = len(out)
        body = OBJECTS[number] if isinstance(OBJECTS[number], bytes) else OBJECTS[number].encode("latin-1")
        out += b"%d 0 obj\n%s\nendobj\n" % (number, body)
    size, xref = max(OBJECTS) + 1, len(out)
    out += b"xref\n0 %d\n0000000000 65535 f \n" % size
    for number in range(1, size):
        out += b"%010d 00000 n \n" % offsets[number] if number in offsets else b"0000000000 65535 f \n"
    out += b"trailer\n<< /Size %d /Root 1 0 R /Info 15 0 R >>\nstartxref\n%d\n%%%%EOF\n" % (size, xref)
    (Path(sys.argv[1]) / "redact.pdf").write_bytes(out)


if __name__ == "__main__":
    main()
