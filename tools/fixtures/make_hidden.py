#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 The Papricot Authors
# SPDX-License-Identifier: AGPL-3.0-or-later
"""Writes hidden.pdf, the document of the contract for removing hidden data, to the folder given as the only argument
(HiddenDocument in :core:testing describes it).

Two pages (A4) with a line of text each, and in every place a document can hold more than its pages show, a text that
starts with "Secret-" and the kind of data it is: details, scripts, attachments, layers, thumbnails, private (what apps keep for
themselves), versions, links and comments. tools/corpus/check-sanitized.py searches files for them.

The awkward places: both pages share their resources; hidden text stands between shown words on one line, one line
stretched and another turned; a form shown on the page holds hidden text; one text shows only while the hidden layer
is off; a hidden drawing is described in the document's structure, as are a link and a comment; a script goes on to
another action, which stays; and an earlier version of page 2 is still in the file, before an update.

    python3 -I tools/fixtures/make_hidden.py core/testing/src/main/assets/papricot-fixtures
"""

import sys
from pathlib import Path

HIDDEN, SHOWN = 20, 21


def stream(entries, data):
    data = data.encode("latin-1")
    return ("<< %s /Length %d >>\nstream\n" % (entries, len(data))).encode("latin-1") + data + b"\nendstream"


def xmp(mark):
    return stream("/Type /Metadata /Subtype /XML", (
        '<?xpacket begin="" id="W5M0MpCehiHzreSzNTczkc9d"?><x:xmpmeta xmlns:x="adobe:ns:meta/">'
        '<rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#"><rdf:Description rdf:about="" '
        'xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:title><rdf:Alt><rdf:li xml:lang="x-default">%s</rdf:li></rdf:Alt>'
        '</dc:title></rdf:Description></rdf:RDF></x:xmpmeta><?xpacket end="w"?>') % mark)


def script(mark, more=""):
    return "<< /S /JavaScript /JS (var note = \"Secret-scripts-%s\";)%s >>" % (mark, more)


PAGE_1 = """/P << /MCID 0 >> BDC BT /F1 18 Tf 72 760 Td (Before ) Tj
/OC /Off BDC (Secret-layers-text ) Tj EMC (after) Tj ET EMC
/Figure << /MCID 1 >> BDC /OC /Off BDC 0.8 g 72 600 100 80 re f BT /F1 12 Tf 0 g 80 640 Td (Secret-layers-figure) Tj ET EMC EMC
/OC /WhileOff BDC BT /F1 18 Tf 0 g 72 560 Td (Shown while the layer is off) Tj ET EMC
/OC /On BDC BT /F1 18 Tf 72 520 Td (On a layer that is shown) Tj ET EMC
q BT /F1 14 Tf 60 Tz 2 Tc 72 480 Td (Narrow ) Tj /OC /Off BDC [(Secret-lay) -300 (ers-narrow )] TJ EMC (and on) Tj ET
BT /F1 14 Tf 0.9 0.4 -0.4 0.9 320 400 Tm (Turned ) Tj /OC /Off BDC (Secret-layers-turned ) Tj EMC (and on) Tj ET Q
q /HiddenForm Do Q q /Form Do Q q /OC /Off BDC 50 0 0 50 300 600 cm /Image Do EMC Q
"""
PAGE_2 = "BT /F1 18 Tf 72 760 Td (Page two) Tj ET\n"
OLD_PAGE_2 = "BT /F1 18 Tf 72 760 Td (Secret-versions-text) Tj ET\n"
THUMB = "Secret-thumbnails-pixels".ljust(8 * 8 * 3, ".")
PICTURE = "Secret-layers-pixels".ljust(8 * 8 * 3, ".")
LOOK = "/Type /XObject /Subtype /Form /BBox [0 0 100 20] /Resources << /Font << /F1 5 0 R >> >>"

OBJECTS = {
    1: "<< /Type /Catalog /Pages 2 0 R /Metadata 10 0 R /OpenAction 11 0 R /AF [15 0 R] /AcroForm 40 0 R /MarkInfo << /Marked true >>"
       " /StructTreeRoot 50 0 R /PieceInfo << /AnApp << /LastModified (D:20260101) /Private (Secret-private-document) >> >>"
       " /SpiderInfo << /V 1.25 /C [<< /URL (https://example.org/Secret-private-source) >>] >>"
       " /Names << /JavaScript << /Names [(start) 12 0 R] >> /EmbeddedFiles << /Names [(Secret-attachments-key) 15 0 R] >> >>"
       " /OCProperties << /OCGs [%d 0 R %d 0 R] /D << /Name (Secret-layers-setting) /BaseState /ON /OFF [%d 0 R]"
       " /Order [%d 0 R %d 0 R] >> /Configs [<< /Name (Secret-layers-other) /OFF [%d 0 R] >>] >> >>"
       % (HIDDEN, SHOWN, HIDDEN, HIDDEN, SHOWN, SHOWN),
    2: "<< /Type /Pages /Kids [3 0 R 4 0 R] /Count 2 /MediaBox [0 0 595 842] /Resources 6 0 R >>",
    3: "<< /Type /Page /Parent 2 0 R /Contents 7 0 R /StructParents 0 /Tabs /S /Thumb 9 0 R /LastModified (D:20260101)"
       " /PieceInfo << /AnApp << /LastModified (D:20260101) /Private (Secret-private-page) >> >>"
       " /AA << /O %s >> /Annots [30 0 R 31 0 R 32 0 R 33 0 R 34 0 R 35 0 R 36 0 R 41 0 R] >>" % script("page"),
    4: "<< /Type /Page /Parent 2 0 R /Contents 8 0 R /Metadata 14 0 R /Annots [37 0 R] >>",
    5: "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>",
    6: "<< /Font << /F1 5 0 R >> /XObject 22 0 R /Properties << /Off %d 0 R /On %d 0 R /WhileOff 23 0 R >> >>" % (HIDDEN, SHOWN),
    7: stream("", PAGE_1),
    8: stream("", OLD_PAGE_2),
    9: stream("/Width 8 /Height 8 /BitsPerComponent 8 /ColorSpace /DeviceRGB", THUMB),
    10: xmp("Secret-details-xmp"),
    11: script("open", " /Next << /S /GoTo /D [4 0 R /Fit] >>"),
    12: script("document"),
    13: "<< /Title (Secret-details-title) /Author (Secret-details-author) /Producer (Secret-details-producer) >>",
    14: xmp("Secret-details-page"),
    15: "<< /Type /Filespec /F (Secret-attachments-name.txt) /EF << /F 16 0 R >> /AFRelationship /Data >>",
    16: stream("/Type /EmbeddedFile", "Secret-attachments-content"),
    HIDDEN: "<< /Type /OCG /Name (Secret-layers-name) >>",
    SHOWN: "<< /Type /OCG /Name (A shown layer) >>",
    22: "<< /HiddenForm 24 0 R /Form 25 0 R /Image 26 0 R >>",
    23: "<< /Type /OCMD /OCGs [%d 0 R] /P /AllOff >>" % HIDDEN,
    24: stream("/Type /XObject /Subtype /Form /BBox [0 0 595 842] /OC %d 0 R /Resources 6 0 R" % HIDDEN,
               "BT /F1 18 Tf 72 480 Td (Secret-layers-form) Tj ET"),
    25: stream("/Type /XObject /Subtype /Form /BBox [0 0 595 842] /Resources 6 0 R",
               "BT /F1 18 Tf 72 440 Td (In a form ) Tj /OC /Off BDC (Secret-layers-inner ) Tj EMC (as well) Tj ET"),
    26: stream("/Type /XObject /Subtype /Image /Width 8 /Height 8 /BitsPerComponent 8 /ColorSpace /DeviceRGB", PICTURE),
    30: "<< /Type /Annot /Subtype /Link /Rect [72 400 200 420] /Border [0 0 0] /StructParent 1"
        " /A << /S /URI /URI (https://example.org/Secret-links-address) >> >>",
    31: "<< /Type /Annot /Subtype /Link /Rect [220 400 320 420] /Border [0 0 0] /Contents (Secret-links-script)"
        " /A %s >>" % script("link", " /Next [%s << /S /GoTo /D [4 0 R /Fit] >>]" % script("next")),
    32: "<< /Type /Annot /Subtype /Text /Rect [400 700 420 720] /Name /Comment /Contents (Secret-comments-note) /T (Secret-comments-author)"
        " /C [1 0.8 0] /StructParent 2 /Popup 33 0 R /AP << /N 38 0 R >> >>",
    33: "<< /Type /Annot /Subtype /Popup /Rect [430 600 560 700] /Parent 32 0 R >>",
    34: "<< /Type /Annot /Subtype /Text /Rect [400 700 420 720] /Name /Comment /Contents (Secret-comments-reply) /IRT 32 0 R"
        " /AP << /N 38 0 R >> >>",
    35: "<< /Type /Annot /Subtype /FileAttachment /Rect [400 640 420 660] /Contents (Secret-attachments-pinned) /FS 15 0 R /AP << /N 38 0 R >> >>",
    36: "<< /Type /Annot /Subtype /Square /Rect [400 560 500 580] /C [1 0 0] /Contents (Secret-layers-annotation) /OC %d 0 R /AP << /N 39 0 R >> >>"
        % HIDDEN,
    37: "<< /Type /Annot /Subtype /Link /Rect [72 755 160 780] /Border [0 0 0] /Contents (Secret-links-page) /Dest [3 0 R /Fit] >>",
    38: stream(LOOK, "1 0.8 0 rg 0 0 100 20 re f"),
    39: stream(LOOK, "BT /F1 12 Tf 2 4 Td (Secret-layers-look) Tj ET"),
    40: "<< /Fields [41 0 R] /CO [41 0 R] /DA (/Helv 0 Tf 0 g) /DR << /Font << /Helv 5 0 R >> >> /XFA 43 0 R >>",
    41: "<< /Type /Annot /Subtype /Widget /FT /Tx /T (name) /V (Kept) /DA (/Helv 12 Tf 0 g) /Rect [72 340 272 360] /P 3 0 R /F 4"
        " /AA << /K %s /C 42 0 R >> /AP << /N 44 0 R >> >>" % script("keystroke"),
    42: script("calculate"),
    43: stream("", "<xdp:xdp xmlns:xdp=\"http://ns.adobe.com/xdp/\"><template><script>Secret-scripts-xfa</script></template></xdp:xdp>"),
    44: stream(LOOK.replace("100 20", "200 20").replace("/F1", "/Helv"), "/Tx BMC BT /Helv 12 Tf 0 g 2 5 Td (Kept) Tj ET EMC"),
    50: "<< /Type /StructTreeRoot /K 51 0 R /ParentTree << /Nums [0 [52 0 R 53 0 R] 1 54 0 R 2 55 0 R] >> /ParentTreeNextKey 3 >>",
    51: "<< /Type /StructElem /S /Document /P 50 0 R /K [52 0 R 53 0 R 54 0 R 55 0 R] >>",
    52: "<< /Type /StructElem /S /P /P 51 0 R /Pg 3 0 R /K 0 >>",
    53: "<< /Type /StructElem /S /Figure /P 51 0 R /Pg 3 0 R /K 1 /Alt (Secret-layers-description) >>",
    54: "<< /Type /StructElem /S /Link /P 51 0 R /Pg 3 0 R /K << /Type /OBJR /Obj 30 0 R >> /Alt (Secret-links-description) >>",
    55: "<< /Type /StructElem /S /Annot /P 51 0 R /Pg 3 0 R /K [<< /Type /OBJR /Obj 32 0 R >>] /Alt (Secret-comments-description) >>",
}
UPDATE = {8: stream("", PAGE_2)}


def write(out, objects, size, previous):
    offsets = {}
    for number in sorted(objects):
        offsets[number] = len(out)
        body = objects[number] if isinstance(objects[number], bytes) else objects[number].encode("latin-1")
        out += b"%d 0 obj\n%s\nendobj\n" % (number, body)
    xref = len(out)
    out += b"xref\n"
    if previous is None:
        out += b"0 %d\n0000000000 65535 f \n" % size
        for number in range(1, size):
            out += b"%010d 00000 n \n" % offsets[number] if number in offsets else b"0000000000 65535 f \n"
    else:
        for number, offset in offsets.items():
            out += b"%d 1\n%010d 00000 n \n" % (number, offset)
    link = b"" if previous is None else b" /Prev %d" % previous
    out += b"trailer\n<< /Size %d /Root 1 0 R /Info 13 0 R%s >>\nstartxref\n%d\n%%%%EOF\n" % (size, link, xref)
    return xref


def main():
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    out = bytearray(b"%PDF-1.7\n%\xe2\xe3\xcf\xd3\n")
    size = max(OBJECTS) + 1
    first = write(out, OBJECTS, size, None)
    write(out, UPDATE, size, first)
    (Path(sys.argv[1]) / "hidden.pdf").write_bytes(out)


if __name__ == "__main__":
    main()
