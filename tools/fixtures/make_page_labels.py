#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 The Papricot Authors
# SPDX-License-Identifier: AGPL-3.0-or-later
"""Writes page-labels.pdf, the engine contract's document with page labels, to the path given as the only argument.

Seven empty A6 pages labeled "Cover", "i", "ii", "1", "2", "3" and "Annex Ä-AA" (PageLabelsDocument in :core:testing
describes them). The labels form a number tree with an intermediate level, an indirect label dictionary and a prefix
written as a UTF-16 text string, so a reader must handle the parts of the format real files use.
The output is deterministic: the same script writes the same bytes.

    python3 -I tools/fixtures/make_page_labels.py core/testing/src/main/assets/papricot-fixtures/page-labels.pdf
"""

import sys
from pathlib import Path

PAGE_COUNT = 7
A6 = (298, 420)


def utf16(text):
    """A PDF text string in UTF-16BE with its byte order mark, as a hex string."""
    return "<FEFF" + text.encode("utf-16-be").hex().upper() + ">"


def build():
    # Object numbers: 1 catalog, 2 page tree, 3..9 pages, 10 empty contents, 11 label root, 12 and 13 its kids,
    # 14 an indirect label dictionary.
    pages = list(range(3, 3 + PAGE_COUNT))
    objects = {
        1: "<< /Type /Catalog /Pages 2 0 R /PageLabels 11 0 R >>",
        2: "<< /Type /Pages /Kids [%s] /Count %d >>" % (" ".join("%d 0 R" % n for n in pages), PAGE_COUNT),
        10: "<< /Length 0 >>\nstream\n\nendstream",
        11: "<< /Kids [12 0 R 13 0 R] >>",
        12: "<< /Limits [0 3] /Nums [0 << /P (Cover) >> 1 14 0 R 3 << /S /D >>] >>",
        13: "<< /Limits [6 6] /Nums [6 << /S /A /St 27 /P %s >>] >>" % utf16("Annex Ä-"),
        14: "<< /Type /PageLabel /S /r >>",
    }
    for number in pages:
        objects[number] = "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 %d %d] /Resources << >> /Contents 10 0 R >>" % A6

    out = bytearray(b"%PDF-1.7\n%\xe2\xe3\xcf\xd3\n")
    offsets = {}
    for number in sorted(objects):
        offsets[number] = len(out)
        out += b"%d 0 obj\n%s\nendobj\n" % (number, objects[number].encode("latin-1"))
    size = max(objects) + 1
    xref = len(out)
    out += b"xref\n0 %d\n0000000000 65535 f \n" % size
    for number in range(1, size):
        if number in offsets:
            out += b"%010d 00000 n \n" % offsets[number]
        else:
            out += b"0000000000 65535 f \n"
    out += b"trailer\n<< /Size %d /Root 1 0 R >>\nstartxref\n%d\n%%%%EOF\n" % (size, xref)
    return bytes(out)


def main():
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    Path(sys.argv[1]).write_bytes(build())


if __name__ == "__main__":
    main()
