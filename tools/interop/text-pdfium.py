#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 The Papricot Authors
# SPDX-License-Identifier: AGPL-3.0-or-later
"""Reads the text of PDFs with PDFium, as Chrome does, for the check of protected files (tools/corpus/check-protected.py).

Usage: text-pdfium.py PAGES < [{"path": ..., "password": ...}, ...]
Writes a JSON list with, for each, the text of its first PAGES pages, or null if PDFium does not open it.
"""

import json
import os
import sys

# Importing a sibling script must not leave a bytecode cache in the source tree.
sys.dont_write_bytecode = True
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from fetch import pypdfium2_dir  # noqa: E402

sys.path.insert(0, pypdfium2_dir())
import pypdfium2  # noqa: E402


def text_of(path, password, pages):
    try:
        document = pypdfium2.PdfDocument(path, password=password or None)
    except pypdfium2.PdfiumError:
        return None
    try:
        return [document[index].get_textpage().get_text_bounded() for index in range(min(pages, len(document)))]
    except pypdfium2.PdfiumError:
        return []
    finally:
        document.close()


if __name__ == "__main__":
    if len(sys.argv) != 2:
        print(__doc__)
        sys.exit(2)
    json.dump([text_of(one["path"], one["password"], int(sys.argv[1])) for one in json.load(sys.stdin)], sys.stdout)
