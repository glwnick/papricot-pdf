#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 The Papricot Authors
# SPDX-License-Identifier: AGPL-3.0-or-later
"""Writes forms.pdf, the forms contract's document, to the folder given as the only argument (FormsDocument in
:core:testing describes it).

Page 1 (A4) holds one field of each kind with the options that change how it is filled: text fields plain, multiline,
comb, password, read-only, required, with a number format, with a date format and with a Hebrew value; two checkboxes,
one on; two radio groups, one that must keep a button on and one that may have none; an editable combo box whose
choices show other text than they set; a list box; a list box taking several values, two of them chosen, one below the
rows it shows; a push button; a signature field; and a hidden field, which is not
seen and so not reported.
Some fields have a default value (/DV), which resetting the form gives them.
The "name" field has a widget on each page, so filling it changes both; page 2 also holds a text field whose
appearance turns its text a quarter turn (`/MK /R 90`), written upwards in a tall, narrow box, and two more date fields:
one by a numbered date format (`AFDate_Format(2)`), one whose script is a stream of its parent field.
Text and choice fields have no appearance streams, as many forms written by simple tools have none; buttons have
theirs, which name their on states, as every form tool writes them.

    python3 -I tools/fixtures/make_forms.py core/testing/src/main/assets/papricot-fixtures
"""

import sys
from pathlib import Path


def text(value):
    """A PDF text string: PDF's own encoding for plain ASCII, UTF-16BE with its byte order mark otherwise."""
    if value.isascii():
        return "(" + value.replace("\\", "\\\\").replace("(", "\\(").replace(")", "\\)").replace("\n", "\\n") + ")"
    return "<FEFF" + value.encode("utf-16-be").hex().upper() + ">"


READ_ONLY = 1
REQUIRED = 2
MULTILINE = 1 << 12
PASSWORD = 1 << 13
NO_TOGGLE_TO_OFF = 1 << 14
RADIO = 1 << 15
PUSH_BUTTON = 1 << 16
COMBO = 1 << 17
EDIT = 1 << 18
MULTI_SELECT = 1 << 21
COMB = 1 << 24

ON, OFF = 8, 9

SIGNATURE_FIELD = 30

# A date field's format script, kept as a stream, as form tools write longer scripts.
RENEWAL_SCRIPT = 40


def appearances(*states):
    """An appearance dictionary with the given on states and Off, as form tools write for buttons."""
    return "/AP << /N << %s /Off %d 0 R >> >>" % (" ".join("/%s %d 0 R" % (s, ON) for s in states), OFF)


# Fields: object number -> (dictionary entries, page or None for a field with widgets of its own).
# Object numbers are the widgets' ids, which FormsDocument names.
FIELDS = {
    10: ("/FT /Tx /T (name) /TU (Your name) /V (Dana Levi) /DV (Dana Levi) /Kids [11 0 R 12 0 R]", None),
    11: ("/Parent 10 0 R /Rect [72 760 300 780]", 1),
    12: ("/Parent 10 0 R /Rect [72 760 300 780]", 2),
    13: ("/FT /Tx /T (notes) /Ff %d /V %s /Rect [72 680 300 740]" % (MULTILINE, text("First line\nSecond line")), 1),
    14: ("/FT /Tx /T (code) /Ff %d /MaxLen 5 /V (12) /Rect [320 760 420 780]" % COMB, 1),
    15: ("/FT /Tx /T (pin) /Ff %d /Rect [320 720 420 740]" % PASSWORD, 1),
    16: ("/FT /Tx /T (id) /Ff %d /V (A-17) /DV (A-17) /Rect [440 760 520 780]" % READ_ONLY, 1),
    17: ("/FT /Tx /T (email) /Ff %d /DA (/Helv 10 Tf 0 0 1 rg) /Q 1 /BS << /W 2 >> /Rect [72 640 300 660]" % REQUIRED, 1),
    18: ("/FT /Tx /T (amount) /Q 2 /DA (/Helv 9 Tf 0.5 g) /Rect [320 640 420 660] /AA << /F << /S /JavaScript "
         "/JS (AFNumber_Format\\(2, 0, 0, 0, \"\", true\\);) >> >>", 1),
    19: ("/FT /Tx /T (born) /Rect [440 640 520 660] /AA << /F << /S /JavaScript "
         "/JS (AFDate_FormatEx\\(\"dd/mm/yyyy\"\\);) >> >>", 1),
    20: ("/FT /Tx /T (city) /V %s /Rect [72 600 300 620]" % text("תל אביב"), 1),
    21: ("/FT /Btn /T (agree) /V /Off /AS /Off /MK << /CA (4) >> /Rect [72 560 88 576] " + appearances("Yes"), 1),
    22: ("/FT /Btn /T (news) /V /Yes /DV /Yes /AS /Yes /MK << /CA (4) >> /Rect [100 560 116 576] " + appearances("Yes"), 1),
    23: ("/FT /Btn /T (color) /Ff %d /V /Green /DV /Red /Kids [24 0 R 25 0 R 26 0 R]" % (RADIO | NO_TOGGLE_TO_OFF), None),
    24: ("/Parent 23 0 R /AS /Off /Rect [72 520 88 536] " + appearances("Red"), 1),
    25: ("/Parent 23 0 R /AS /Green /Rect [100 520 116 536] " + appearances("Green"), 1),
    26: ("/Parent 23 0 R /AS /Off /Rect [128 520 144 536] " + appearances("Blue"), 1),
    27: ("/FT /Ch /T (country) /Ff %d /Opt [[(fr) (France)] [(de) (Germany)] [(il) (Israel)]] /V (de) /DV (fr) "
         "/Rect [72 470 300 490]" % (COMBO | EDIT), 1),
    28: ("/FT /Ch /T (size) /Opt [(Small) (Medium) (Large)] /V (Medium) /Rect [320 420 420 490]", 1),
    29: ("/FT /Btn /T (reset) /Ff %d /Rect [440 470 520 490] /MK << /CA (Reset) >>" % PUSH_BUTTON, 1),
    30: ("/FT /Sig /T (Signature) /Rect [72 380 300 420]", 1),
    31: ("/FT /Tx /T (secret) /F 2 /V (Hidden) /Rect [320 380 420 400]", 1),
    32: ("/FT /Btn /T (plan) /Ff %d /V /Off /Kids [33 0 R 34 0 R]" % RADIO, None),
    33: ("/Parent 32 0 R /AS /Off /Rect [72 340 88 356] " + appearances("Basic"), 1),
    34: ("/Parent 32 0 R /AS /Off /Rect [100 340 116 356] " + appearances("Pro"), 1),
    35: ("/FT /Tx /T (up) /V (Upwards) /MK << /R 90 >> /Rect [540 560 560 780]", 2),
    36: ("/FT /Ch /T (toppings) /Ff %d /Opt [(Cheese) (Olives) (Basil) (Mushrooms) (Onions)] /V [(Olives) (Onions)] /DV [(Basil) (Cheese)] "
         "/Rect [440 380 540 420]" % MULTI_SELECT, 1),
    37: ("/FT /Tx /T (since) /Rect [72 700 200 720] /AA << /F << /S /JavaScript /JS (AFDate_Format\\(2\\);) >> >>", 2),
    38: ("/FT /Tx /T (renewal) /AA << /F << /S /JavaScript /JS %d 0 R >> >> /Kids [39 0 R]" % RENEWAL_SCRIPT, None),
    39: ("/Parent 38 0 R /Rect [72 660 200 680]", 2),
}
TOP_LEVEL = [10, 13, 14, 15, 16, 17, 18, 19, 20, 21, 22, 23, 27, 28, 29, 30, 31, 32, 35, 36, 37, 38]


def build(catalog="", form="", signature="", more=None, fields=()):
    """
    The document, with entries added to its [catalog], its [form] and its [signature] field, [more] objects and top-level
    [fields] among them, for make_signed_form.py.
    """
    # Object numbers: 1 catalog, 2 page tree, 3 and 4 pages, 5 empty contents, 6 and 7 fonts, 8 and 9 appearances.
    pages = {page: [n for n, (_, p) in FIELDS.items() if p == page] for page in (1, 2)}
    objects = {
        1: "<< /Type /Catalog /Pages 2 0 R /AcroForm << %s/Fields [%s] /DA (/Helv 0 Tf 0 g) "
           "/DR << /Font << /Helv 6 0 R /ZaDb 7 0 R >> >> >> %s>>" % (form and form + " ", " ".join("%d 0 R" % n for n in (*TOP_LEVEL, *fields)), catalog and catalog + " "),
        2: "<< /Type /Pages /Kids [3 0 R 4 0 R] /Count 2 >>",
        3: "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 595 842] /Resources << >> /Contents 5 0 R /Annots [%s] >>"
           % " ".join("%d 0 R" % n for n in pages[1]),
        4: "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 595 842] /Resources << >> /Contents 5 0 R /Annots [%s] >>"
           % " ".join("%d 0 R" % n for n in pages[2]),
        5: "<< /Length 0 >>\nstream\n\nendstream",
        6: "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>",
        7: "<< /Type /Font /Subtype /Type1 /BaseFont /ZapfDingbats >>",
    }
    on = b"0 g BT /ZaDb 12 Tf 2 3 Td (4) Tj ET"
    objects[ON] = "<< /Type /XObject /Subtype /Form /BBox [0 0 16 16] /Resources << /Font << /ZaDb 7 0 R >> >> " \
                  "/Length %d >>\nstream\n%s\nendstream" % (len(on), on.decode())
    objects[OFF] = "<< /Type /XObject /Subtype /Form /BBox [0 0 16 16] /Length 0 >>\nstream\n\nendstream"
    script = b'AFDate_FormatEx("yyyy-mm-dd");'
    objects[RENEWAL_SCRIPT] = "<< /Length %d >>\nstream\n%s\nendstream" % (len(script), script.decode())
    for number, (entries, page) in FIELDS.items():
        if number == SIGNATURE_FIELD and signature:
            entries += " " + signature
        if page is None:
            objects[number] = "<< %s >>" % entries
        else:
            objects[number] = "<< /Type /Annot /Subtype /Widget %s /F %s /P %d 0 R >>" % (
                entries.replace("/F 2 ", ""), "2" if "/F 2 " in entries else "4", page + 2)

    objects.update(more or {})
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
    (Path(sys.argv[1]) / "forms.pdf").write_bytes(build())


if __name__ == "__main__":
    main()
