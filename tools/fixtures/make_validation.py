#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 The Papricot Authors
# SPDX-License-Identifier: AGPL-3.0-or-later
"""Makes the signed documents the tests of signature validation read (docs/adr/0062-signature-validation.md), in
core/testing's assets under `validation/`: the forms contract's document (make_forms.py), signed with the tests' own
certificates (make_certificates.py) by pyHanko, then left alone or changed in one of the ways a signature is there to tell.

`expected.json` says of each signature what pyHanko, a checker of its own, makes of it, with the tests' root authority
trusted, and the app has to agree: whether the signed bytes are as they were (`intact`), whether the signature over them is
right (`valid`), whether its certificate is trusted (`trusted`), and what changed after it (`changes`: NONE, LTA_UPDATES,
FORM_FILLING or OTHER, null for what cannot be told). A file pyHanko cannot read has `unreadable`.

    python3 -P tools/fixtures/make_validation.py            makes them all again
    python3 -P tools/fixtures/make_validation.py --check    asks pyHanko about the files as they are
"""

import datetime
import io
import json
import logging
import os
import sys
import warnings

sys.dont_write_bytecode = True
HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.join(HERE, "..", "interop"))
from fetch import pyhanko_dir  # noqa: E402

sys.path.insert(0, pyhanko_dir())
warnings.filterwarnings("ignore")
logging.disable(logging.CRITICAL)

from asn1crypto import keys, pem, x509  # noqa: E402
from cryptography import x509 as made  # noqa: E402
from cryptography.hazmat.primitives import hashes, serialization  # noqa: E402
from cryptography.hazmat.primitives.asymmetric import rsa  # noqa: E402
from cryptography.x509.oid import NameOID  # noqa: E402
from pyhanko.pdf_utils import generic  # noqa: E402
from pyhanko.pdf_utils.incremental_writer import IncrementalPdfFileWriter  # noqa: E402
from pyhanko.pdf_utils.reader import PdfFileReader  # noqa: E402
from pyhanko.sign import signers  # noqa: E402
from pyhanko.sign.fields import FieldMDPAction, FieldMDPSpec, MDPPerm, SigFieldSpec, SigSeedSubFilter, append_signature_field  # noqa: E402
from pyhanko.sign.timestamps.dummy_client import DummyTimeStamper  # noqa: E402
from pyhanko.sign.validation import validate_pdf_signature, validate_pdf_timestamp  # noqa: E402
from pyhanko_certvalidator.context import ValidationContext  # noqa: E402
from pyhanko_certvalidator.registry import SimpleCertificateStore  # noqa: E402

ASSETS = os.path.join(HERE, "..", "..", "core", "testing", "src", "main", "assets", "papricot-fixtures")
FOLDER = os.path.join(ASSETS, "validation")
CERTIFICATES = os.path.join(ASSETS, "certificates")
FIELD = "Signature"
# The number of an object the forms document does not have.
AHEAD = 47
NOW = datetime.datetime(2026, 12, 25, 12, tzinfo=datetime.timezone.utc)


def read(*path):
    with open(os.path.join(ASSETS, *path), "rb") as f:
        return f.read()


def pkcs12(file):
    return signers.SimpleSigner.load_pkcs12(os.path.join(CERTIFICATES, file), passphrase=b"papricot")


def self_signed():
    """A signer whose certificate only its owner vouches for."""
    key = rsa.generate_private_key(public_exponent=65537, key_size=2048)
    name = made.Name([made.NameAttribute(NameOID.COMMON_NAME, "Ion Self")])
    start = datetime.datetime(2026, 1, 1, tzinfo=datetime.timezone.utc)
    usage = made.KeyUsage(True, True, *[False] * 7)
    own = (made.CertificateBuilder().subject_name(name).issuer_name(name).public_key(key.public_key())
           .serial_number(made.random_serial_number()).not_valid_before(start).not_valid_after(start.replace(year=2075))
           .add_extension(usage, critical=True).sign(key, hashes.SHA256()))
    return signers.SimpleSigner(
        signing_cert=x509.Certificate.load(own.public_bytes(serialization.Encoding.DER)),
        signing_key=keys.PrivateKeyInfo.load(key.private_bytes(
            serialization.Encoding.DER, serialization.PrivateFormat.PKCS8, serialization.NoEncryption())),
        cert_registry=SimpleCertificateStore())


def timestamper():
    signer = pkcs12("rsa.p12")
    return DummyTimeStamper(signer.signing_cert, signer.signing_key, signer.cert_registry, fixed_dt=NOW)


def signed(data, signer, field=FIELD, stamped=False, lock=None, **options):
    writer = IncrementalPdfFileWriter(io.BytesIO(data))
    if field != FIELD:
        append_signature_field(writer, SigFieldSpec(field, on_page=1, box=(72, 72, 300, 120)))
    if lock is not None:
        # Its signature takes over what the field says it locks.
        next(f for f in writer.root["/AcroForm"]["/Fields"] if f.get_object().raw_get("/T") == FIELD).get_object()["/Lock"] = \
            lock.as_sig_field_lock()
    options.setdefault("subfilter", SigSeedSubFilter.PADES)
    metadata = signers.PdfSignatureMetadata(field_name=field, reason="Agreed", location="Iași", **options)
    return signers.sign_pdf(writer, metadata, signer=signer, timestamper=timestamper() if stamped else None).getvalue()


def later(data, change):
    """[data] with [change], made on a writer that appends to it, after it."""
    writer = IncrementalPdfFileWriter(io.BytesIO(data))
    change(writer)
    out = io.BytesIO()
    writer.write(out)
    return out.getvalue()


def fill(writer, name="notes"):
    field = next(f.get_object() for f in writer.root["/AcroForm"]["/Fields"] if f.get_object().get("/T") == name)
    field["/V"] = generic.pdf_string("Filled in later")
    writer.update_container(field)


def annotate(writer):
    page = writer.root["/Pages"]["/Kids"][0].get_object()
    square = generic.DictionaryObject({
        generic.pdf_name("/Type"): generic.pdf_name("/Annot"), generic.pdf_name("/Subtype"): generic.pdf_name("/Square"),
        generic.pdf_name("/Rect"): generic.ArrayObject(map(generic.NumberObject, (100, 100, 200, 150)))})
    page["/Annots"].append(writer.add_object(square))
    writer.update_container(page["/Annots"])


def rewrite_page(writer):
    page = writer.root["/Pages"]["/Kids"][1].get_object()
    page["/Contents"] = writer.add_object(generic.StreamObject(stream_data=b"0 0 1 rg 100 100 200 200 re f"))
    writer.update_container(page)


def refer_ahead(writer):
    """Page 2 refers to an object there is none of yet: the page shows nothing for it, until someone writes one."""
    page = writer.root["/Pages"]["/Kids"][1].get_object()
    page["/Contents"] = generic.ArrayObject([page.raw_get("/Contents"), generic.IndirectObject(AHEAD, 0, writer)])
    writer.update_container(page)


def write_ahead(writer):
    """What page 2 shows changes, which pyHanko takes for a detail and the app must not."""
    writer.objects[(0, AHEAD)] = generic.StreamObject(stream_data=b"q 1 0 0 rg 100 100 200 200 re f Q")


def rename(writer):
    """The document's title, which no page shows."""
    writer.set_info(writer.add_object(generic.DictionaryObject({generic.pdf_name("/Title"): generic.pdf_string("Another title")})))


def contents_at(data):
    start = data.index(b"/Contents <") + len(b"/Contents <")
    return start, data.index(b">", start)


def tampered(data):
    changed = bytearray(data)
    changed[data.index(b"Dana Levi")] ^= 1
    return bytes(changed)


def garbage(data):
    start, end = contents_at(data)
    return data[:start] + b"3082ffff".ljust(end - start, b"a") + data[end:]


def forged(data):
    """The signature itself changed in its last bytes, which are the signed digest's."""
    start, _ = contents_at(data)
    size = 4 + int(data[start + 4:start + 8], 16)
    last = start + 2 * size - 1
    return data[:last] + (b"0" if data[last:last + 1] != b"0" else b"1") + data[last + 1:]


def gap(data):
    """A signature that says it covers less than all but itself: the ten bytes after it are anyone's."""
    start = data.index(b"/ByteRange [") + len(b"/ByteRange [")
    end = data.index(b"]", start)
    first, first_end, second, length = map(int, data[start:end].split())
    numbers = b"%d %d %d %d" % (first, first_end, second + 10, length - 10)
    return data[:start] + numbers.ljust(end - start) + data[end:]


def documents():
    plain = read("forms.pdf")
    ana, dan = pkcs12("rsa.p12"), pkcs12("ec.p12")
    by_ana = signed(plain, ana)
    locks = FieldMDPSpec(FieldMDPAction.INCLUDE, ["notes"])
    return {
        "valid": by_ana,
        "valid-old-format": signed(plain, ana, subfilter=SigSeedSubFilter.ADOBE_PKCS7_DETACHED, md_algorithm="sha512"),
        "timestamped": signed(plain, ana, stamped=True),
        "two": signed(by_ana, dan, field="Second"),
        "renamed": later(by_ana, rename),
        "filled": later(by_ana, fill),
        "filled-locked": later(signed(plain, ana, lock=locks), fill),
        "filled-certified": later(signed(plain, ana, certify=True, docmdp_permissions=MDPPerm.NO_CHANGES), fill),
        "annotated": later(by_ana, annotate),
        "page-changed": later(by_ana, rewrite_page),
        "page-changed-then-signed": signed(later(by_ana, rewrite_page), dan, field="Second"),
        "written-ahead": later(signed(later(plain, refer_ahead), ana), write_ahead),
        "expired": signed(plain, pkcs12("expired.p12")),
        "self-signed": signed(plain, self_signed()),
        "sha1": signed(plain, ana, subfilter=SigSeedSubFilter.ADOBE_PKCS7_DETACHED, md_algorithm="sha1"),
        "tampered": tampered(by_ana),
        "forged": forged(by_ana),
        "garbage": garbage(by_ana),
        "gap": gap(by_ana),
        "document-timestamp": signers.PdfTimeStamper(timestamper(), field_name="Stamp").timestamp_pdf(
            IncrementalPdfFileWriter(io.BytesIO(by_ana)), "sha256").getvalue(),
    }


def verdict(signature, root):
    context = ValidationContext(trust_roots=[root], revocation_mode="soft-fail", allow_fetching=False)
    try:
        check = validate_pdf_timestamp if signature.sig_object_type == "/DocTimeStamp" else validate_pdf_signature
        status = check(signature, context)
    except Exception as error:  # pylint: disable=broad-except
        return {"field": signature.field_name, "unreadable": type(error).__name__}
    changes = getattr(status, "modification_level", None)
    return {
        "field": signature.field_name, "intact": status.intact, "valid": status.valid, "trusted": status.trusted,
        "changes": changes.name if changes is not None else None, "allowed": getattr(status, "docmdp_ok", None),
        "coverage": status.coverage.name,
    }


def verdicts(data):
    root = x509.Certificate.load(pem.unarmor(read("certificates", "root.pem"))[2])
    try:
        return [verdict(signature, root) for signature in PdfFileReader(io.BytesIO(data), strict=False).embedded_signatures]
    except Exception as error:  # pylint: disable=broad-except
        return [{"unreadable": type(error).__name__}]


def main():
    listed = os.path.join(FOLDER, "expected.json")
    if sys.argv[1:] == ["--check"]:
        with open(listed, encoding="utf-8") as f:
            expected = json.load(f)
        wrong = [name for name, told in expected.items() if verdicts(read("validation", f"{name}.pdf")) != told]
        sys.exit(f"pyHanko says otherwise now of: {', '.join(wrong)}" if wrong else 0)
    if sys.argv[1:]:
        sys.exit(__doc__)
    os.makedirs(FOLDER, exist_ok=True)
    expected = {}
    for name, data in documents().items():
        with open(os.path.join(FOLDER, f"{name}.pdf"), "wb") as f:
            f.write(data)
        expected[name] = verdicts(data)
        print(name, len(data), *expected[name], sep="\n  ")
    with open(listed, "w", encoding="utf-8") as f:
        json.dump(expected, f, indent=2)
        f.write("\n")


if __name__ == "__main__":
    main()
