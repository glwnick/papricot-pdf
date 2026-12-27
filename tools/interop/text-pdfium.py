#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 The Papricot Authors
# SPDX-License-Identifier: AGPL-3.0-or-later
"""Prints the text of page 1 of a PDF as PDFium, as Chrome, reads it, for check-interop.py.

Usage: text-pdfium.py PDF
"""

import os
import sys

# Importing a sibling script must not leave a bytecode cache in the source tree.
sys.dont_write_bytecode = True
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from fetch import pypdfium2_dir  # noqa: E402

sys.path.insert(0, pypdfium2_dir())
import pypdfium2  # noqa: E402


if __name__ == "__main__":
    if len(sys.argv) != 2:
        print(__doc__)
        sys.exit(2)
    sys.stdout.reconfigure(encoding="utf-8")
    print(pypdfium2.PdfDocument(sys.argv[1])[0].get_textpage().get_text_range())
