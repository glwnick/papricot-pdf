#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 The Papricot Authors
# SPDX-License-Identifier: AGPL-3.0-or-later
"""Writes properties.pdf and properties-protected.pdf, the engine contract's documents with full properties, to the
folder given as the only argument.

Three empty pages of two sizes (US Letter, US Letter, A4), a PDF 1.6 header, and an information dictionary with every
field: text strings in UTF-16 and in PDF's own encoding, with letters from right-to-left and non-Latin scripts, long
values, and dates in two time zones (PropertiesDocument in :core:testing describes them).
qpdf then encrypts it with 128-bit AES and an owner password only, so it opens without a password but denies printing,
copying, changes, annotations, forms and assembly; properties-protected.pdf also has a user password, so it opens with
either, and with the owner's it denies nothing.
qpdf's testing options fix the file's ID and the AES vectors, so the same script and qpdf write the same bytes (made
with qpdf 12.3.2).

    python3 -I tools/fixtures/make_properties.py core/testing/src/main/assets/papricot-fixtures
"""

import subprocess
import sys
import tempfile
from pathlib import Path

LETTER = (612, 792)
A4 = (595, 842)
SIZES = [LETTER, LETTER, A4]
OWNER_PASSWORD = "papricot-owner"
USER_PASSWORD = "papricot"

INFO = {
    "Title": "Annual report 2026: field notes on reading, writing and keeping documents for a long time, with appendices",
    "Author": "Dana Levi (דנה לוי)",
    "Subject": "Übersicht über die Arbeit eines Jahres",
    "Keywords": "reports, archives, PDF, 文書, accessibility, long-term preservation, metadata",
    "Creator": "Papricot fixtures",
    "Producer": "make_properties.py",
}
DATES = {
    "CreationDate": "D:20260314093000+01'00'",
    "ModDate": "D:20261201174512Z",
}


def text(value):
    """A PDF text string: PDF's own encoding for plain ASCII, UTF-16BE with its byte order mark otherwise."""
    if value.isascii():
        return "(" + value.replace("\\", "\\\\").replace("(", "\\(").replace(")", "\\)") + ")"
    return "<FEFF" + value.encode("utf-16-be").hex().upper() + ">"


def build():
    # Object numbers: 1 catalog, 2 page tree, 3 information dictionary, 4 empty contents, 5.. pages.
    pages = list(range(5, 5 + len(SIZES)))
    info = " ".join("/%s %s" % (key, text(value)) for key, value in INFO.items())
    info += " " + " ".join("/%s (%s)" % item for item in DATES.items())
    objects = {
        1: "<< /Type /Catalog /Pages 2 0 R >>",
        2: "<< /Type /Pages /Kids [%s] /Count %d >>" % (" ".join("%d 0 R" % n for n in pages), len(pages)),
        3: "<< %s >>" % info,
        4: "<< /Length 0 >>\nstream\n\nendstream",
    }
    for number, size in zip(pages, SIZES):
        objects[number] = "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 %d %d] /Resources << >> /Contents 4 0 R >>" % size

    out = bytearray(b"%PDF-1.6\n%\xe2\xe3\xcf\xd3\n")
    offsets = {}
    for number in sorted(objects):
        offsets[number] = len(out)
        out += b"%d 0 obj\n%s\nendobj\n" % (number, objects[number].encode("latin-1"))
    size = max(objects) + 1
    xref = len(out)
    out += b"xref\n0 %d\n0000000000 65535 f \n" % size
    for number in range(1, size):
        out += b"%010d 00000 n \n" % offsets[number]
    out += b"trailer\n<< /Size %d /Root 1 0 R /Info 3 0 R >>\nstartxref\n%d\n%%%%EOF\n" % (size, xref)
    return bytes(out)


def encrypt(plain, target, user_password):
    subprocess.run(
        [
            "qpdf", "--static-id", "--static-aes-iv",
            "--encrypt", "--user-password=" + user_password, "--owner-password=" + OWNER_PASSWORD, "--bits=128", "--use-aes=y",
            "--print=none", "--extract=n", "--modify=none", "--annotate=n", "--form=n", "--assemble=n", "--",
            str(plain), str(target),
        ],
        check=True,
    )


def main():
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    with tempfile.TemporaryDirectory() as folder:
        plain = Path(folder) / "plain.pdf"
        plain.write_bytes(build())
        output = Path(sys.argv[1])
        encrypt(plain, output / "properties.pdf", user_password="")
        encrypt(plain, output / "properties-protected.pdf", user_password=USER_PASSWORD)


if __name__ == "__main__":
    main()
