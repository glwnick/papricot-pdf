#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 The Papricot Authors
# SPDX-License-Identifier: AGPL-3.0-or-later
"""Writes scripts.pdf, the form scripts contract's document, to the folder given as the only argument (ScriptsDocument
in :core:testing describes it).

A form whose fields run scripts as Acrobat's forms do (docs/adr/0053-form-scripts.md): Acrobat's own functions for
numbers, dates, ranges, special formats and simple calculations, and scripts of the form's own. Page 1 (A4) holds an
order (a quantity, a price, a rate chosen in a combo box whose choices show other text than they set, a membership
checkbox) and what is calculated from it, a field for each kind of check, and fields whose scripts change others, ask,
speak, ask for what the app does not allow, or never end. Page 2 holds a total calculated from page 1. A document-level
script defines a function a field's script uses.

    python3 -I tools/fixtures/make_scripts.py core/testing/src/main/assets/papricot-fixtures
"""

import sys
from pathlib import Path

READ_ONLY = 1
COMBO = 1 << 17
ON, OFF = 8, 9


def escaped(script):
    return script.replace("\\", "\\\\").replace("(", "\\(").replace(")", "\\)").replace("\n", "\\n")


def scripts(**actions):
    """An additional-actions dictionary: K keystroke, F format, V validate, C calculate."""
    return " /AA << %s >>" % " ".join(
        "/%s << /S /JavaScript /JS (%s) >>" % (event, escaped(script)) for event, script in actions.items())


def number(decimals, **more):
    call = "(%d, 0, 0, 0, \"\", true);" % decimals
    return scripts(K="AFNumber_Keystroke" + call, F="AFNumber_Format" + call, **more)


CHECK = "/AP << /N << /Yes %d 0 R /Off %d 0 R >> >> /MK << /CA (4) >>" % (ON, OFF)
FORBIDDEN = """var done = 0;
var calls = [
  function() { app.launchURL("https://example.org/"); }, function() { app.execMenuItem("Quit"); },
  function() { app.response("Your password?"); }, function() { this.print(); }, function() { this.mailDoc(true); },
  function() { this.submitForm("https://example.org/"); }, function() { app.openDoc("/etc/passwd"); },
  function() { this.saveAs("/sdcard/x.pdf"); }, function() { this.exportDataObject("x"); },
  function() { Net.HTTP.request({}); }, function() { this.getURL("https://example.org/"); }
];
for (var i = 0; i < calls.length; i++) { try { calls[i](); done++; } catch (e) { } }
this.getField("log").value = "tried " + calls.length;"""

# Fields: object number -> (dictionary entries, page). Object numbers are the widgets' ids, which ScriptsDocument names.
FIELDS = {
    10: ("/FT /Tx /T (quantity) /Rect [72 760 172 780]" + number(0), 1),
    11: ("/FT /Tx /T (price) /Rect [192 760 292 780]" + number(2), 1),
    12: ("/FT /Tx /T (total) /Ff %d /Rect [312 760 412 780]" % READ_ONLY
         + number(2, C='AFSimple_Calculate("PRD", new Array ("quantity", "price"));'), 1),
    13: ("/FT /Tx /T (tax) /Ff %d /Rect [432 760 532 780]" % READ_ONLY
         + number(2, C='event.value = this.getField("total").value * this.getField("rate").value / 100;'), 1),
    14: ("/FT /Ch /T (rate) /Ff %d /Opt [[(0) (None)] [(10) (Reduced)] [(20) (Full)]] /V (0) /Rect [72 720 172 740]" % COMBO, 1),
    15: ("/FT /Btn /T (member) /V /Off /AS /Off /Rect [192 720 208 736] " + CHECK, 1),
    16: ("/FT /Tx /T (grand) /Ff %d /Rect [72 760 172 780]" % READ_ONLY
         + number(2, C='var sum = this.getField("total").value + this.getField("tax").value;\n'
                       'event.value = afterDiscount(sum, this.getField("member").value == "Yes");'), 2),
    17: ("/FT /Tx /T (zip) /Rect [72 680 172 700]" + scripts(K="AFSpecial_Keystroke(0);", F="AFSpecial_Format(0);"), 1),
    18: ("/FT /Tx /T (born) /Rect [192 680 292 700]"
         + scripts(K='AFDate_KeystrokeEx("mm/dd/yyyy");', F='AFDate_FormatEx("mm/dd/yyyy");'), 1),
    19: ("/FT /Tx /T (rating) /Rect [312 680 412 700]" + number(0, V="AFRange_Validate(true, 1, true, 5);"), 1),
    20: ("/FT /Tx /T (shout) /Rect [432 680 532 700]" + scripts(K="event.change = event.change.toUpperCase();"), 1),
    21: ("/FT /Tx /T (asks) /Rect [72 640 172 660]"
         + scripts(V='if (app.alert("Replace the name?", 2, 2, "Name") != 4) event.rc = false;'), 1),
    22: ("/FT /Tx /T (speaks) /Rect [192 640 292 660]"
         + scripts(V='app.alert({cMsg: "Thank you, " + event.value + "."});'), 1),
    23: ("/FT /Tx /T (endless) /Rect [312 640 412 660]" + scripts(V="while (true) { }"), 1),
    24: ("/FT /Tx /T (forbidden) /Rect [432 640 532 660]" + scripts(V=FORBIDDEN), 1),
    25: ("/FT /Tx /T (log) /Rect [72 600 172 620]", 1),
    26: ("/FT /Tx /T (all) /Rect [192 600 292 620]"
         + scripts(V='this.getField("box").value = event.value == "" ? "Off" : "Yes";\n'
                     'this.getField("more").display = event.value == "" ? display.hidden : display.visible;'), 1),
    27: ("/FT /Btn /T (box) /V /Off /AS /Off /Rect [312 600 328 616] " + CHECK, 1),
    28: ("/FT /Tx /T (more) /F 2 /Rect [72 720 172 740]", 2),
    29: ("/FT /Tx /T (plain) /V (as it is) /Rect [432 600 532 620]", 1),
}
ORDER = [12, 13, 16]
DOCUMENT_SCRIPT = "function afterDiscount(sum, member) { return member ? sum * 0.9 : sum; }"


def build():
    # Object numbers: 1 catalog, 2 page tree, 3 and 4 pages, 5 empty contents, 6 and 7 fonts, 8 and 9 appearances,
    # 40 the document's script.
    pages = {page: [n for n, (_, p) in FIELDS.items() if p == page] for page in (1, 2)}

    def refs(numbers):
        return " ".join("%d 0 R" % n for n in numbers)

    page = "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 595 842] /Resources << >> /Contents 5 0 R /Annots [%s] >>"
    objects = {
        1: "<< /Type /Catalog /Pages 2 0 R /Names << /JavaScript << /Names [(discount) 40 0 R] >> >> "
           "/AcroForm << /Fields [%s] /CO [%s] /DA (/Helv 0 Tf 0 g) /DR << /Font << /Helv 6 0 R /ZaDb 7 0 R >> >> >> >>"
           % (refs(FIELDS), refs(ORDER)),
        2: "<< /Type /Pages /Kids [3 0 R 4 0 R] /Count 2 >>",
        3: page % refs(pages[1]),
        4: page % refs(pages[2]),
        5: "<< /Length 0 >>\nstream\n\nendstream",
        6: "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>",
        7: "<< /Type /Font /Subtype /Type1 /BaseFont /ZapfDingbats >>",
        40: "<< /S /JavaScript /JS (%s) >>" % escaped(DOCUMENT_SCRIPT),
    }
    on = b"0 g BT /ZaDb 12 Tf 2 3 Td (4) Tj ET"
    objects[ON] = "<< /Type /XObject /Subtype /Form /BBox [0 0 16 16] /Resources << /Font << /ZaDb 7 0 R >> >> " \
                  "/Length %d >>\nstream\n%s\nendstream" % (len(on), on.decode())
    objects[OFF] = "<< /Type /XObject /Subtype /Form /BBox [0 0 16 16] /Length 0 >>\nstream\n\nendstream"
    for number_, (entries, on_page) in FIELDS.items():
        hidden = "/F 2 " in entries
        objects[number_] = "<< /Type /Annot /Subtype /Widget %s /F %d /P %d 0 R >>" % (
            entries.replace("/F 2 ", ""), 2 if hidden else 4, on_page + 2)

    out = bytearray(b"%PDF-1.7\n%\xe2\xe3\xcf\xd3\n")
    offsets = {}
    for number_ in sorted(objects):
        offsets[number_] = len(out)
        out += b"%d 0 obj\n%s\nendobj\n" % (number_, objects[number_].encode("latin-1"))
    size = max(objects) + 1
    xref = len(out)
    out += b"xref\n0 %d\n" % size
    for number_ in range(size):
        out += b"%010d 00000 n \n" % offsets[number_] if number_ in offsets else b"0000000000 65535 f \n"
    out += b"trailer\n<< /Size %d /Root 1 0 R >>\nstartxref\n%d\n%%%%EOF\n" % (size, xref)
    return bytes(out)


def main():
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    (Path(sys.argv[1]) / "scripts.pdf").write_bytes(build())


if __name__ == "__main__":
    main()
