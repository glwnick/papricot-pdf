#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 The Papricot Authors
# SPDX-License-Identifier: AGPL-3.0-or-later
"""Writes signed-form.pdf and certified-form.pdf to the folder given as the only argument: the forms contract's document
(make_forms.py), signed so that it is certified, and only filling in its form and signing it are allowed after. The first
is signed in its signature field (docs/adr/0055-saving-filled-forms.md); the second in a field of its own out of sight, so
its signature field is left to be signed (docs/adr/0059-digital-signing.md).

The signature is a detached PKCS #7 one by `openssl`, with a key and a certificate made for it and thrown away, so every
run writes other files. `pdfsig -nocert` must call it valid, also once the form is filled in and saved.

    python3 -I tools/fixtures/make_signed_form.py core/testing/src/main/assets/papricot-fixtures
"""

import os
import subprocess
import sys
import tempfile
from pathlib import Path

# Importing a sibling script must not leave a bytecode cache in the source tree.
sys.dont_write_bytecode = True
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from make_forms import build  # noqa: E402

# Room for the signature, in bytes, and for the numbers of /ByteRange, in characters.
ROOM = 4096
RANGE_WIDTH = 40
SIGNATURE = 41
CERTIFICATION_FIELD = 42
# Hidden, on page 1 and without an area, as a signature out of sight is.
OWN_FIELD = "<< /Type /Annot /Subtype /Widget /FT /Sig /T (Certification) /V %d 0 R /Rect [0 0 0 0] /F 132 /P 3 0 R >>" % SIGNATURE


def signature_of(data):
    """The detached signature of [data], DER encoded."""
    with tempfile.TemporaryDirectory(prefix="signed-form-") as work:
        key, certificate, signed = (os.path.join(work, name) for name in ("key.pem", "certificate.pem", "data"))
        Path(signed).write_bytes(data)
        subprocess.run(["openssl", "req", "-x509", "-newkey", "rsa:2048", "-nodes", "-keyout", key, "-out", certificate,
                        "-days", "36500", "-subj", "/CN=Papricot test signer"], check=True, stderr=subprocess.DEVNULL)
        return subprocess.run(["openssl", "cms", "-sign", "-binary", "-in", signed, "-signer", certificate, "-inkey", key,
                               "-md", "sha256", "-outform", "DER"], check=True, stdout=subprocess.PIPE).stdout


def signed_form(own_field=False):
    """The document, signed in its signature field, or in a field of its own if [own_field]."""
    signature = "<< /Type /Sig /Filter /Adobe.PPKLite /SubFilter /adbe.pkcs7.detached /M (D:20261224120000Z) /Name (Papricot test signer) " \
                "/Reference [<< /Type /SigRef /TransformMethod /DocMDP /TransformParams << /Type /TransformParams /P 2 /V /1.2 >> >>] " \
                "/ByteRange [%s] /Contents <%s> >>" % (" " * RANGE_WIDTH, "0" * 2 * ROOM)
    data = bytearray(build(
        catalog="/Perms << /DocMDP %d 0 R >>" % SIGNATURE,
        form="/SigFlags 3",
        signature="" if own_field else "/V %d 0 R" % SIGNATURE,
        more={SIGNATURE: signature, **({CERTIFICATION_FIELD: OWN_FIELD} if own_field else {})},
        fields=(CERTIFICATION_FIELD,) if own_field else (),
    ))
    start = data.index(b"/Contents <0") + len(b"/Contents ")
    end = start + 2 * ROOM + 2
    ranges = data.index(b"/ByteRange [") + len(b"/ByteRange [")
    data[ranges:ranges + RANGE_WIDTH] = (b"0 %d %d %d" % (start, end, len(data) - end)).ljust(RANGE_WIDTH)
    signed = signature_of(bytes(data[:start] + data[end:])).hex().encode()
    if len(signed) > 2 * ROOM:
        sys.exit("The signature needs more room")
    data[start + 1:start + 1 + len(signed)] = signed
    return bytes(data)


def main():
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    (Path(sys.argv[1]) / "signed-form.pdf").write_bytes(signed_form())
    (Path(sys.argv[1]) / "certified-form.pdf").write_bytes(signed_form(own_field=True))


if __name__ == "__main__":
    main()
