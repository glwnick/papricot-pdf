#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 The Papricot Authors
# SPDX-License-Identifier: AGPL-3.0-or-later
"""Prints the values of a PDF's form fields as PDFium, as Chrome, reads them, for the checks of filled forms
(tools/corpus/roundtrip.py --filled, tools/corpus/check-filled.py).

Usage: fields-pdfium.py PDF DPI
Writes a JSON object to standard output: "values", each text field's full name and value, and "widgets", each text
field widget as [name, page (from 1), left, top, right, bottom], in pixels of the page rendered at DPI as the renderers
of tools/corpus/roundtrip.py render it; and "fields", the widget of every field that can be filled in, as [name, page,
what it holds, left, top, right, bottom], where a text field or combo box holds its text, a list box the labels of the
options chosen, and a checkbox or radio button whether it is on. Exits 1 if PDFium cannot open the file.
"""

import ctypes
import json
import os
import sys

# Importing a sibling script must not leave a bytecode cache in the source tree.
sys.dont_write_bytecode = True
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from fetch import pypdfium2_dir  # noqa: E402

sys.path.insert(0, pypdfium2_dir())
import pypdfium2  # noqa: E402
import pypdfium2.raw as pdfium  # noqa: E402


def text_of(read):
    """A UTF-16 string PDFium writes through [read] (buffer, length in bytes), which tells the length first."""
    length = read(None, 0)
    if length <= 2:
        return ""
    buffer = ctypes.create_string_buffer(length)
    read(ctypes.cast(buffer, ctypes.POINTER(pdfium.FPDF_WCHAR)), length)
    return buffer.raw[:length - 2].decode("utf-16-le")


def held_by(form, annotation, kind):
    """What the field of [annotation], a widget, holds in it; None for a field that is not filled in."""
    if kind in (pdfium.FPDF_FORMFIELD_TEXTFIELD, pdfium.FPDF_FORMFIELD_COMBOBOX):
        return text_of(lambda buffer, size: pdfium.FPDFAnnot_GetFormFieldValue(form, annotation, buffer, size))
    if kind in (pdfium.FPDF_FORMFIELD_CHECKBOX, pdfium.FPDF_FORMFIELD_RADIOBUTTON):
        return bool(pdfium.FPDFAnnot_IsChecked(form, annotation))
    if kind == pdfium.FPDF_FORMFIELD_LISTBOX:
        return [text_of(lambda buffer, size: pdfium.FPDFAnnot_GetOptionLabel(form, annotation, index, buffer, size))
                for index in range(pdfium.FPDFAnnot_GetOptionCount(form, annotation))
                if pdfium.FPDFAnnot_IsOptionSelected(form, annotation, index)]
    return None


def device_rect(page, annotation, scale):
    """Where [annotation] is on [page] rendered at [scale] pixels a point, its /Rotate and crop box applied."""
    rect = pdfium.FS_RECTF()
    if not pdfium.FPDFAnnot_GetRect(annotation, rect):
        return None
    width, height = round(page.get_width() * scale), round(page.get_height() * scale)
    corners = []
    for x, y in ((rect.left, rect.top), (rect.right, rect.bottom)):
        device_x, device_y = ctypes.c_int(), ctypes.c_int()
        pdfium.FPDF_PageToDevice(page.raw, 0, 0, width, height, 0, x, y, device_x, device_y)
        corners.append((device_x.value, device_y.value))
    (x0, y0), (x1, y1) = corners
    return [min(x0, x1), min(y0, y1), max(x0, x1), max(y0, y1)]


def main(path, dpi):
    try:
        document = pypdfium2.PdfDocument(path)
    except pypdfium2.PdfiumError as e:
        print(f"PDFium cannot open {path}: {e}", file=sys.stderr)
        return 1
    values, widgets, fields = {}, [], []
    scale = float(dpi) / 72
    try:
        document.init_forms()
        form = document.formenv.raw
        for index in range(len(document)):
            page = document[index]
            for number in range(pdfium.FPDFPage_GetAnnotCount(page.raw)):
                annotation = pdfium.FPDFPage_GetAnnot(page.raw, number)
                try:
                    if pdfium.FPDFAnnot_GetSubtype(annotation) != pdfium.FPDF_ANNOT_WIDGET:
                        continue
                    kind = pdfium.FPDFAnnot_GetFormFieldType(form, annotation)
                    held = held_by(form, annotation, kind)
                    if held is None:
                        continue
                    name = text_of(lambda buffer, size: pdfium.FPDFAnnot_GetFormFieldName(form, annotation, buffer, size))
                    place = device_rect(page, annotation, scale)
                    if place:
                        fields.append([name, index + 1, held, *place])
                    if kind == pdfium.FPDF_FORMFIELD_TEXTFIELD:
                        values[name] = held
                        if place:
                            widgets.append([name, index + 1, *place])
                finally:
                    pdfium.FPDFPage_CloseAnnot(annotation)
            page.close()
    finally:
        document.close()
    print(json.dumps({"values": values, "widgets": widgets, "fields": fields}))
    return 0


if __name__ == "__main__":
    if len(sys.argv) != 3:
        print(__doc__)
        sys.exit(2)
    sys.exit(main(*sys.argv[1:]))
