#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 The Papricot Authors
# SPDX-License-Identifier: AGPL-3.0-or-later
"""Writes tagged.pdf, the engine contract's tagged document, to the path given as the only argument.

One A5 page (TaggedDocument in :core:testing describes it) with three lines of text, each a paragraph of its own in the
structure tree.
The tree reads them in an order that is neither the one they have on the page, from the top down, nor the one the content
stream draws them in, so only an engine that follows the tree reads them as the tree says.
The output is deterministic: the same script writes the same bytes.

    python3 -I tools/fixtures/make_tagged.py core/testing/src/main/assets/papricot-fixtures/tagged.pdf
"""

import sys
from pathlib import Path

WIDTH, HEIGHT = 420, 595
LEFT, SIZE = 40, 12

# The paragraphs in the structure tree's order, with the height of their baseline on the page.
PARAGRAPHS = [
    ("First in the structure tree.", 420),
    ("Second in the structure tree.", 540),
    ("Third in the structure tree.", 480),
]

# The order the content stream draws them in, by their place in PARAGRAPHS; each one's MCID is its place in this list.
DRAWN = [2, 0, 1]

# Object numbers.
CATALOG, PAGES, FONT, PAGE, TREE_ROOT, CONTENT, DOCUMENT = range(1, 8)
FIRST_PARAGRAPH = 8


def text(value):
    return value.replace("\\", "\\\\").replace("(", "\\(").replace(")", "\\)")


def content():
    lines = []
    for mcid, paragraph in enumerate(DRAWN):
        line, baseline = PARAGRAPHS[paragraph]
        lines.append("/P << /MCID %d >> BDC BT /F1 %d Tf %d %d Td (%s) Tj ET EMC" % (mcid, SIZE, LEFT, baseline, text(line)))
    stream = "\n".join(lines)
    return "<< /Length %d >>\nstream\n%s\nendstream" % (len(stream), stream)


def ref(number):
    return "%d 0 R" % number


def build():
    paragraphs = [FIRST_PARAGRAPH + i for i in range(len(PARAGRAPHS))]
    # The parent tree maps each MCID of the page to the element it belongs to.
    by_mcid = " ".join(ref(paragraphs[paragraph]) for paragraph in DRAWN)
    objects = [
        "<< /Type /Catalog /Pages %s /StructTreeRoot %s /MarkInfo << /Marked true >> /Lang (en) >>" % (ref(PAGES), ref(TREE_ROOT)),
        "<< /Type /Pages /Kids [%s] /Count 1 >>" % ref(PAGE),
        "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>",
        "<< /Type /Page /Parent %s /MediaBox [0 0 %d %d] /Resources << /Font << /F1 %s >> >> /Contents %s /StructParents 0 >>"
        % (ref(PAGES), WIDTH, HEIGHT, ref(FONT), ref(CONTENT)),
        "<< /Type /StructTreeRoot /K %s /ParentTree << /Nums [0 [%s]] >> /ParentTreeNextKey 1 >>" % (ref(DOCUMENT), by_mcid),
        content(),
        "<< /Type /StructElem /S /Document /P %s /K [%s] >>" % (ref(TREE_ROOT), " ".join(ref(p) for p in paragraphs)),
    ]
    for paragraph in range(len(PARAGRAPHS)):
        mcid = DRAWN.index(paragraph)
        objects.append("<< /Type /StructElem /S /P /P %s /Pg %s /K %d >>" % (ref(DOCUMENT), ref(PAGE), mcid))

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
