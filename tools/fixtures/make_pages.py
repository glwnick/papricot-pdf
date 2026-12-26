#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 The Papricot Authors
# SPDX-License-Identifier: AGPL-3.0-or-later
"""Writes pages.pdf, the engine contract's document for changing pages, to the path given as the only argument.

Seven pages (PagesDocument in :core:testing describes them), each with its number in words and a colored box, in a page
tree of three levels whose nodes hold their sizes, crop boxes, rotation and fonts.
All that can lead to a page does: links by page, by name and by count, an outline, named destinations, page
labels, an opening action, form fields shown on two pages, a note with a reply, and tags.
The output is deterministic: the same script writes the same bytes.

    python3 -I tools/fixtures/make_pages.py core/testing/src/main/assets/papricot-fixtures/pages.pdf
"""

import sys
from pathlib import Path

NAMES = ["one", "two", "three", "four", "five", "six", "seven"]
COLORS = ["1 0 0", "0 0.6 0", "0 0 1", "1 0.6 0", "0.6 0 0.8", "0 0.6 0.6", "0.5 0.5 0.5"]
BOXES = ["50 100 100 100"] * 3 + ["20 20 40 40"] + ["30 40 60 40"] * 3
TAGGED = {0: 0, 2: 1, 4: 2}  # Page to its place in the list of parents.

# Object numbers.
CATALOG, ROOT, FIRST_NODE, LAST_NODE, INNER_NODE, FONT, INFO = range(1, 8)
PAGES = list(range(10, 17))
CONTENTS = list(range(20, 27))
OUTLINE, ITEM_FIRST, ITEM_PART, ITEM_FOURTH, ITEM_FIFTH, ITEM_LAST = range(30, 36)
LINK_THREE, LINK_FOUR, LINK_SIX = range(40, 43)
NAME, EMAIL, EMAIL_TWO, EMAIL_FIVE, AGREE, ADDRESS, CITY = range(50, 57)
LOOK_ON, LOOK_OFF = 58, 59
SQUARE, NOTE, REPLY, POPUP = range(60, 64)
TREE, DOCUMENT, ELEMENT_ONE, ELEMENT_THREE, ELEMENT_FIVE = range(70, 75)


def ref(number):
    return "%d 0 R" % number


def refs(numbers):
    return "[%s]" % " ".join(ref(n) for n in numbers)


def stream(dictionary, content):
    return "<< %s /Length %d >>\nstream\n%s\nendstream" % (dictionary, len(content), content)


def widget(page, rect, rest):
    return "<< /Type /Annot /Subtype /Widget /F 4 /P %s /Rect [%s] %s >>" % (ref(PAGES[page]), rect, rest)


def item(title, parent, rest):
    return "<< /Title (%s) /Parent %s %s >>" % (title, ref(parent), rest)


def element(page, rest=""):
    return "<< /Type /StructElem /S /P /P %s /Pg %s /K 0 %s >>" % (ref(DOCUMENT), ref(PAGES[page]), rest)


def build():
    text = "/FT /Tx /DA (/Helv 12 Tf 0 g)"
    objects = {
        CATALOG: "<< /Type /Catalog /Pages %s /Outlines %s /OpenAction [%s /Fit]"
        " /Names << /Dests << /Kids [90 0 R 91 0 R] >> >>"
        " /PageLabels << /Nums [0 << /S /r >> 2 << /S /D >> 5 << /P (A-) /S /D >>] >>"
        " /AcroForm << /Fields %s /DA (/Helv 12 Tf 0 g) /DR << /Font << /Helv %s >> >> >>"
        " /StructTreeRoot %s /MarkInfo << /Marked true >> /Lang (en) >>"
        % (ref(ROOT), ref(OUTLINE), ref(PAGES[3]), refs([NAME, EMAIL, AGREE, ADDRESS]), ref(FONT), ref(TREE)),
        ROOT: "<< /Type /Pages /Kids %s /Count 7 >>" % refs([FIRST_NODE, PAGES[3], LAST_NODE]),
        FIRST_NODE: "<< /Type /Pages /Parent %s /Kids %s /Count 3 /MediaBox [0 0 300 400] /Resources << /Font << /F1 %s >> >> >>"
        % (ref(ROOT), refs(PAGES[:3]), ref(FONT)),
        LAST_NODE: "<< /Type /Pages /Parent %s /Kids %s /Count 3 /MediaBox [0 0 300 400] /CropBox [0 0 300 200] /Rotate 90"
        " /Resources << /Font << /F1 %s >> >> >>" % (ref(ROOT), refs(PAGES[4:6] + [INNER_NODE]), ref(FONT)),
        INNER_NODE: "<< /Type /Pages /Parent %s /Kids %s /Count 1 >>" % (ref(LAST_NODE), refs(PAGES[6:])),
        FONT: "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>",
        INFO: "<< /Title (Pages) /Author (Papricot) >>",
        OUTLINE: "<< /Type /Outlines /First %s /Last %s /Count 5 >>" % (ref(ITEM_FIRST), ref(ITEM_LAST)),
        ITEM_FIRST: item("First", OUTLINE, "/Next %s /Dest [%s /XYZ null 400 null]" % (ref(ITEM_PART), ref(PAGES[0]))),
        ITEM_PART: item("Part two", OUTLINE, "/Prev %s /Next %s /First %s /Last %s /Count 2"
                        % (ref(ITEM_FIRST), ref(ITEM_LAST), ref(ITEM_FOURTH), ref(ITEM_FIFTH))),
        ITEM_FOURTH: item("Fourth", ITEM_PART, "/Next %s /Dest (fourth)" % ref(ITEM_FIFTH)),
        ITEM_FIFTH: item("Fifth", ITEM_PART, "/Prev %s /A << /S /GoTo /D [%s /Fit] >>" % (ref(ITEM_FOURTH), ref(PAGES[4]))),
        ITEM_LAST: item("Last", OUTLINE, "/Prev %s /Dest (last)" % ref(ITEM_PART)),
        LINK_THREE: "<< /Type /Annot /Subtype /Link /Border [0 0 0] /Rect [50 300 150 320] /Dest [%s /XYZ 0 400 0] >>" % ref(PAGES[2]),
        LINK_FOUR: "<< /Type /Annot /Subtype /Link /Border [0 0 0] /Rect [50 330 150 350] /Dest (fourth) >>",
        LINK_SIX: "<< /Type /Annot /Subtype /Link /Border [0 0 0] /Rect [50 300 150 320] /A << /S /GoTo /D [5 /Fit] >> >>",
        NAME: widget(1, "50 40 150 60", "%s /T (name) /V (Ann)" % text),
        EMAIL: "<< %s /T (email) /V (ann@example.org) /Kids %s >>" % (text, refs([EMAIL_TWO, EMAIL_FIVE])),
        EMAIL_TWO: widget(1, "160 40 280 60", "/Parent %s" % ref(EMAIL)),
        EMAIL_FIVE: widget(4, "160 40 280 60", "/Parent %s" % ref(EMAIL)),
        AGREE: widget(4, "160 80 180 100", "/FT /Btn /T (agree) /V /Yes /AS /Yes /AP << /N << /Yes %s /Off %s >> >>"
                      % (ref(LOOK_ON), ref(LOOK_OFF))),
        ADDRESS: "<< /T (address) /Kids %s >>" % refs([CITY]),
        CITY: widget(4, "160 110 280 130", "%s /T (city) /V (Paris) /Parent %s" % (text, ref(ADDRESS))),
        LOOK_ON: stream("/Type /XObject /Subtype /Form /BBox [0 0 20 20]", "0 g 4 4 12 12 re f"),
        LOOK_OFF: stream("/Type /XObject /Subtype /Form /BBox [0 0 20 20]", ""),
        SQUARE: "<< /Type /Annot /Subtype /Square /F 4 /P %s /Rect [200 300 250 350] /IC [0.5 0.8 0.5] /C [0 0 0] >>" % ref(PAGES[2]),
        NOTE: "<< /Type /Annot /Subtype /Text /F 4 /P %s /Rect [200 200 220 220] /Contents (A note) /T (Ann) /Popup %s >>"
        % (ref(PAGES[2]), ref(POPUP)),
        REPLY: "<< /Type /Annot /Subtype /Text /F 4 /P %s /Rect [200 200 220 220] /Contents (A reply) /T (Ben) /IRT %s >>"
        % (ref(PAGES[2]), ref(NOTE)),
        POPUP: "<< /Type /Annot /Subtype /Popup /P %s /Rect [100 200 200 300] /Parent %s >>" % (ref(PAGES[2]), ref(NOTE)),
        TREE: "<< /Type /StructTreeRoot /K %s /ParentTree << /Kids [92 0 R 93 0 R] >> /ParentTreeNextKey 3"
        " /IDTree << /Names [(five) %s] >> >>" % (ref(DOCUMENT), ref(ELEMENT_FIVE)),
        DOCUMENT: "<< /Type /StructElem /S /Document /P %s /K %s >>" % (ref(TREE), refs([ELEMENT_ONE, ELEMENT_THREE, ELEMENT_FIVE])),
        ELEMENT_ONE: element(0),
        ELEMENT_THREE: element(2),
        ELEMENT_FIVE: element(4, "/ID (five) /ActualText (Page five)"),
        90: "<< /Limits [(fourth) (fourth)] /Names [(fourth) << /D [%s /Fit] >>] >>" % ref(PAGES[3]),
        91: "<< /Limits [(last) (third)] /Names [(last) [%s /Fit] (second) [%s /Fit] (third) [%s /Fit]] >>"
        % (ref(PAGES[6]), ref(PAGES[1]), ref(PAGES[2])),
        92: "<< /Limits [0 1] /Nums [0 %s 1 %s] >>" % (refs([ELEMENT_ONE]), refs([ELEMENT_THREE])),
        93: "<< /Limits [2 2] /Nums [2 %s] >>" % refs([ELEMENT_FIVE]),
    }
    annotations = {
        0: [LINK_THREE, LINK_FOUR],
        1: [LINK_SIX, NAME, EMAIL_TWO],
        2: [SQUARE, NOTE, REPLY, POPUP],
        4: [EMAIL_FIVE, AGREE, CITY],
    }
    parents = [FIRST_NODE] * 3 + [ROOT] + [LAST_NODE] * 2 + [INNER_NODE]
    for index, number in enumerate(PAGES):
        rest = ""
        if index in annotations:
            rest += " /Annots %s" % refs(annotations[index])
        if index in TAGGED:
            rest += " /StructParents %d" % TAGGED[index]
        if index == 3:
            rest += " /MediaBox [0 0 200 200] /Resources << /Font << /F1 %s >> >>" % ref(FONT)
        if index == 6:
            rest += " /Rotate 0"
        objects[number] = "<< /Type /Page /Parent %s /Contents %s%s >>" % (ref(parents[index]), ref(CONTENTS[index]), rest)
        words = "BT 0 g /F1 14 Tf 20 180 Td (Page %s) Tj ET" % NAMES[index]
        if index in TAGGED:
            words = "/P << /MCID 0 >> BDC %s EMC" % words
        objects[CONTENTS[index]] = stream("", "%s rg %s re f\n%s" % (COLORS[index], BOXES[index], words))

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
    out += b"trailer\n<< /Size %d /Root %s /Info %s >>\nstartxref\n%d\n%%%%EOF\n" % (
        size, ref(CATALOG).encode(), ref(INFO).encode(), xref)
    return bytes(out)


def main():
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    Path(sys.argv[1]).write_bytes(build())


if __name__ == "__main__":
    main()
