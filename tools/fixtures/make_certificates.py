#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 The Papricot Authors
# SPDX-License-Identifier: AGPL-3.0-or-later
"""Makes the certificates the tests of digital signatures sign with, in core/testing's assets.

A root and an intermediate authority that exist nowhere else, and under them:

  - rsa.p12: "Ana Pop", RSA 2048, with its whole chain, as today's tools write PKCS#12 files (AES-256, SHA-256);
  - ec.p12: "Dan Stan", on the curve P-256, likewise;
  - legacy.p12 and ec-legacy.p12: both again, as older tools and Windows write them (Triple DES, SHA-1);
  - oldest.p12: Ana Pop's once more, as programs of the 1990s did (40-bit RC2), written by `openssl`;
  - bare.p12: hers without the check of the password that the others have;
  - expired.p12: "Old Stamp", whose time ran out in 2021;
  - root.pem: the root's certificate, which a checker trusts.

The password of each file is "papricot". The keys are for tests alone and protect nothing: anyone can read them here. They
are made anew each time, so run this only to change what the certificates say.

Usage: make_certificates.py
"""

import datetime
import os
import subprocess
import tempfile

from cryptography import x509
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec, rsa
from cryptography.hazmat.primitives.serialization import pkcs12
from cryptography.x509.oid import NameOID

HERE = os.path.dirname(os.path.abspath(__file__))
ASSETS = os.path.join(HERE, "..", "..", "core", "testing", "src", "main", "assets", "papricot-fixtures", "certificates")
PASSWORD = b"papricot"
START = datetime.datetime(2026, 1, 1, tzinfo=datetime.timezone.utc)
END = datetime.datetime(2075, 12, 31, tzinfo=datetime.timezone.utc)


def name(common_name, unit="Tests"):
    return x509.Name([
        x509.NameAttribute(NameOID.COUNTRY_NAME, "RO"),
        x509.NameAttribute(NameOID.ORGANIZATION_NAME, "Papricot"),
        x509.NameAttribute(NameOID.ORGANIZATIONAL_UNIT_NAME, unit),
        x509.NameAttribute(NameOID.COMMON_NAME, common_name),
    ])


def rsa_key():
    return rsa.generate_private_key(public_exponent=65537, key_size=2048)


def usage(signs_certificates):
    return x509.KeyUsage(
        digital_signature=not signs_certificates, content_commitment=not signs_certificates, key_encipherment=False,
        data_encipherment=False, key_agreement=False, key_cert_sign=signs_certificates, crl_sign=signs_certificates,
        encipher_only=False, decipher_only=False)


def certificate(subject, key, issuer, issuer_key, is_authority, start=START, end=END):
    builder = (
        x509.CertificateBuilder()
        .subject_name(subject)
        .issuer_name(issuer)
        .public_key(key.public_key())
        .serial_number(x509.random_serial_number())
        .not_valid_before(start)
        .not_valid_after(end)
        .add_extension(x509.BasicConstraints(ca=is_authority, path_length=None), critical=True)
        .add_extension(usage(is_authority), critical=True)
        .add_extension(x509.SubjectKeyIdentifier.from_public_key(key.public_key()), critical=False)
        .add_extension(x509.AuthorityKeyIdentifier.from_issuer_public_key(issuer_key.public_key()), critical=False)
    )
    return builder.sign(issuer_key, hashes.SHA256())


def modern():
    return serialization.BestAvailableEncryption(PASSWORD)


def legacy():
    return (
        serialization.PrivateFormat.PKCS12.encryption_builder()
        .kdf_rounds(2048)
        .key_cert_algorithm(pkcs12.PBES.PBESv1SHA1And3KeyTripleDESCBC)
        .hmac_hash(hashes.SHA1())
        .build(PASSWORD)
    )


def write(file, data):
    with open(os.path.join(ASSETS, file), "wb") as out:
        out.write(data)


def by_openssl(key, own, chain, *options):
    """A PKCS#12 file made by `openssl`, which writes kinds `cryptography` does not."""
    with tempfile.TemporaryDirectory() as folder:
        source = os.path.join(folder, "all.pem")
        plain = (serialization.Encoding.PEM, serialization.PrivateFormat.PKCS8, serialization.NoEncryption())
        with open(source, "wb") as out:
            out.write(key.private_bytes(*plain))
            for certificate_ in [own, *chain]:
                out.write(certificate_.public_bytes(serialization.Encoding.PEM))
        return subprocess.run(
            ["openssl", "pkcs12", "-export", "-in", source, "-name", "Ana Pop", "-passout", f"pass:{PASSWORD.decode()}", *options],
            stdout=subprocess.PIPE, check=True).stdout


def main():
    os.makedirs(ASSETS, exist_ok=True)
    root_key, middle_key = rsa_key(), rsa_key()
    root_name, middle_name = name("Papricot Test Root"), name("Papricot Test Authority")
    root = certificate(root_name, root_key, root_name, root_key, True)
    middle = certificate(middle_name, middle_key, root_name, root_key, True)
    chain = [middle, root]

    ana_key, dan_key, old_key = rsa_key(), ec.generate_private_key(ec.SECP256R1()), rsa_key()
    ana = certificate(name("Ana Pop"), ana_key, middle_name, middle_key, False)
    dan = certificate(name("Dan Stan"), dan_key, middle_name, middle_key, False)
    old = certificate(name("Old Stamp"), old_key, middle_name, middle_key, False,
                      START.replace(year=2020), START.replace(year=2021))

    write("rsa.p12", pkcs12.serialize_key_and_certificates(b"Ana Pop", ana_key, ana, chain, modern()))
    write("ec.p12", pkcs12.serialize_key_and_certificates(b"Dan Stan", dan_key, dan, chain, modern()))
    write("legacy.p12", pkcs12.serialize_key_and_certificates(b"Ana Pop", ana_key, ana, chain, legacy()))
    write("ec-legacy.p12", pkcs12.serialize_key_and_certificates(b"Dan Stan", dan_key, dan, chain, legacy()))
    write("oldest.p12", by_openssl(ana_key, ana, chain, "-legacy", "-certpbe", "PBE-SHA1-RC2-40", "-keypbe", "PBE-SHA1-3DES"))
    write("bare.p12", by_openssl(ana_key, ana, chain, "-nomac"))
    write("expired.p12", pkcs12.serialize_key_and_certificates(b"Old Stamp", old_key, old, chain, modern()))
    write("root.pem", root.public_bytes(serialization.Encoding.PEM))
    print(f"Wrote {', '.join(sorted(os.listdir(ASSETS)))}")


if __name__ == "__main__":
    main()
