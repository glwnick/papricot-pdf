#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 The Papricot Authors
# SPDX-License-Identifier: AGPL-3.0-or-later
"""Renders pages of a PDF with PDFium, as Chrome shows them, for the round-trip checks (tools/corpus/roundtrip.py).

Usage: render-pdfium.py PDF PAGES DPI OUT_DIR gray|color annotations|plain|forms
With forms, form fields are drawn as Chrome draws them in a form being filled in, through PDFium's form filling;
otherwise from their appearance streams, with the other annotations. Writes OUT_DIR/p-0001.pgm (or .ppm in color) for pages 1..PAGES, as far as the document has them; exits 1 if PDFium
cannot open it.
"""

import os
import sys

# Importing a sibling script must not leave a bytecode cache in the source tree.
sys.dont_write_bytecode = True
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from fetch import pypdfium2_dir  # noqa: E402

sys.path.insert(0, pypdfium2_dir())
import pypdfium2  # noqa: E402


def main(path, pages, dpi, out_dir, mode, annotations):
    try:
        document = pypdfium2.PdfDocument(path)
    except pypdfium2.PdfiumError as e:
        print(f"PDFium cannot open {path}: {e}", file=sys.stderr)
        return 1
    gray = mode == "gray"
    forms = annotations == "forms"
    try:
        if forms:
            document.init_forms()
        for index in range(min(int(pages), len(document))):
            page = document[index]
            # Forms are drawn as Chrome draws them, from their appearance streams.
            bitmap = page.render(scale=float(dpi) / 72, grayscale=gray, draw_annots=annotations != "plain",
                                 may_draw_forms=forms)
            image = bitmap.to_pil().convert("L" if gray else "RGB")
            image.save(os.path.join(out_dir, f"p-{index + 1:04d}.{'pgm' if gray else 'ppm'}"))
            page.close()
    finally:
        document.close()
    return 0


if __name__ == "__main__":
    if len(sys.argv) != 7:
        print(__doc__)
        sys.exit(2)
    sys.exit(main(*sys.argv[1:]))
