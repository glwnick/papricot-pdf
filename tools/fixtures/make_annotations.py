#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 The Papricot Authors
# SPDX-License-Identifier: AGPL-3.0-or-later
"""Writes annotations.pdf, the engine contract's document with annotations made elsewhere, to the folder given as the
only argument (AnnotationsDocument in :core:testing describes it).

Page 1 (A4) holds one annotation of each common kind, with the properties other apps write: a filled square with a
border, half opaque, with its author, text and both dates; a highlight with quad points; an ink stroke; a sticky note
with its icon and pop-up window, a reply in Hebrew and a reply that accepts it (a review status, hidden as other editors
write it); a text box; a line; a polygon. A link, the note's pop-up window and an unsigned signature field are
annotations in the file too, but not marks a reader makes, so an engine must not report them; the signature field is the
document's one signature field. A hidden note is not seen, so it is not reported either.
Page 2 has its media box away from the origin, as cropped or imposed pages do, with one square on it, so coordinates
are checked where the page does not start at (0, 0).
No annotation has an appearance stream, as many files written by hand or by simple tools have none.

    python3 -I tools/fixtures/make_annotations.py core/testing/src/main/assets/papricot-fixtures
"""

import sys
from pathlib import Path


def text(value):
    """A PDF text string: PDF's own encoding for plain ASCII, UTF-16BE with its byte order mark otherwise."""
    if value.isascii():
        return "(" + value.replace("\\", "\\\\").replace("(", "\\(").replace(")", "\\)") + ")"
    return "<FEFF" + value.encode("utf-16-be").hex().upper() + ">"


# Object numbers are the annotations' ids, which AnnotationsDocument names.
PAGE_ONE = {
    10: "/Subtype /Square /Rect [100 600 250 700] /C [1 0 0] /IC [0 0 1] /BS << /W 2 >> /CA 0.5 "
        "/Contents (A square) /T (Dana Levi) /CreationDate (D:20261130080000Z) /M (D:20261201120000Z)",
    11: "/Subtype /Highlight /Rect [72 750 200 770] /QuadPoints [72 770 200 770 72 750 200 750] /C [1 1 0] /T (Dana Levi)",
    12: "/Subtype /Ink /Rect [300 400 400 500] /InkList [[310 410 350 490 390 410]] /C [0 0.5 0] /BS << /W 3 >>",
    13: "/Subtype /Text /Rect [450 700 470 720] /C [1 0.8 0] /Name /Comment /Contents (A note) /T (Dana Levi) /Popup 14 0 R",
    14: "/Subtype /Popup /Rect [470 620 590 720] /Parent 13 0 R",
    # A reply in the note's look, as other apps write one: renderers draw it where the note is.
    15: "/Subtype /Text /Rect [450 700 470 720] /C [1 0.8 0] /Name /Comment /IRT 13 0 R /Contents %s /T (Sam)" % text("Answer: כן"),
    16: "/Subtype /Link /Rect [72 50 200 70] /A << /S /URI /URI (https://example.org) >>",
    17: "/Subtype /FreeText /Rect [100 300 300 340] /Contents (Text box) /DA (/Helv 12 Tf 0 0 0 rg)",
    18: "/Subtype /Line /Rect [100 100 300 200] /L [110 110 290 190] /C [0 0 0]",
    19: "/Subtype /Polygon /Rect [350 100 500 250] /Vertices [360 110 490 110 425 240] /C [0 0 1]",
    21: "/Subtype /Widget /FT /Sig /T (Signature) /F 4 /Rect [400 30 550 70]",
    22: "/Subtype /Text /Rect [450 700 470 720] /IRT 13 0 R /State (Accepted) /StateModel (Review) /F 30 "
        "/Contents (Accepted set by Sam) /T (Sam)",
    23: "/Subtype /Text /Rect [500 700 520 720] /F 2 /Contents (Hidden)",
}
PAGE_TWO = {
    20: "/Subtype /Square /Rect [200 800 300 900] /C [0 0 0]",
}


def build():
    # Object numbers: 1 catalog, 2 page tree, 3 and 4 pages, 5 empty contents, 10.. annotations.
    objects = {
        1: "<< /Type /Catalog /Pages 2 0 R /AcroForm << /Fields [21 0 R] /SigFlags 1 >> >>",
        2: "<< /Type /Pages /Kids [3 0 R 4 0 R] /Count 2 >>",
        3: "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 595 842] /Resources << >> /Contents 5 0 R /Annots [%s] >>"
           % " ".join("%d 0 R" % n for n in PAGE_ONE),
        4: "<< /Type /Page /Parent 2 0 R /MediaBox [100 100 695 942] /Resources << >> /Contents 5 0 R /Annots [%s] >>"
           % " ".join("%d 0 R" % n for n in PAGE_TWO),
        5: "<< /Length 0 >>\nstream\n\nendstream",
    }
    for number, entries in {**PAGE_ONE, **PAGE_TWO}.items():
        parent = 3 if number in PAGE_ONE else 4
        objects[number] = "<< /Type /Annot %s /P %d 0 R >>" % (entries, parent)

    out = bytearray(b"%PDF-1.7\n%\xe2\xe3\xcf\xd3\n")
    offsets = {}
    for number in sorted(objects):
        offsets[number] = len(out)
        out += b"%d 0 obj\n%s\nendobj\n" % (number, objects[number].encode("latin-1"))
    size = max(objects) + 1
    xref = len(out)
    out += b"xref\n0 %d\n" % size
    for number in range(size):
        if number in offsets:
            out += b"%010d 00000 n \n" % offsets[number]
        else:
            out += b"0000000000 65535 f \n"
    out += b"trailer\n<< /Size %d /Root 1 0 R >>\nstartxref\n%d\n%%%%EOF\n" % (size, xref)
    return bytes(out)


def main():
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    (Path(sys.argv[1]) / "annotations.pdf").write_bytes(build())


if __name__ == "__main__":
    main()
