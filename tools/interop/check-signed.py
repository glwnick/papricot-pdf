#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 The Papricot Authors
# SPDX-License-Identifier: AGPL-3.0-or-later
"""Validates the files the app signed digitally with pdfsig (Poppler, NSS) and pyHanko (docs/adr/0059-digital-signing.md).

The device tests leave signed files in /data/local/tmp/papricot-signed on each device, each with NAME.json saying who
signed it, in order, after anyone who had already: {"signers": ["Ana Pop", ...]}, with the "password" it opens with, and
what it was before the last of them: NAME.before, or its "original" in the corpus. "corpus" names the file of the corpus it
came from either way: what was wrong with that one before is not the app's doing. Forms signed through the app's screens
(SignFormEndToEndTest, CertificatesEndToEndTest) are in /data/local/tmp/papricot-signed-app, some with the "values" their
fields must hold and the "reason" the last signature must state. One that is "edited" had other changes saved along with the
signature, so it is not compared with how it was drawn before.
For each file:

  - qpdf finds nothing wrong with it, and it begins with the bytes it had before it was signed;
  - pdfsig calls every signature valid, and the last covers the whole file;
  - pyHanko finds every signature intact and valid, made by the one it should be, under the tests' root authority, with
    nothing changed after it that a signature does not allow;
  - pyHanko's own check of the PAdES baseline (ETSI EN 319 102-1) passes, the signature is an ETSI.CAdES.detached one and
    has the attributes B-B asks for and not the one it forbids;
  - Poppler, Ghostscript, PDFium and pdf.js draw it as before, but for the signature (roundtrip.py --signed).

First the check proves on files it signs itself that it accepts good signatures and rejects broken ones.

Usage: check-signed.py [FOLDER]   (a folder of such files, or the devices from `adb devices`)
"""

import asyncio
import importlib.util
import io
import json
import logging
import os
import re
import shutil
import subprocess
import sys
import tempfile
import warnings
from concurrent.futures import ProcessPoolExecutor

sys.dont_write_bytecode = True
HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.join(HERE, "..", "corpus"))
from roundtrip import validate_signed  # noqa: E402

# The fetch.py beside this script, by its path: the one in tools/corpus has its name.
FETCH = importlib.util.spec_from_file_location("interop_fetch", os.path.join(HERE, "fetch.py"))
fetch = importlib.util.module_from_spec(FETCH)
FETCH.loader.exec_module(fetch)
sys.path.insert(0, fetch.pyhanko_dir())
warnings.filterwarnings("ignore")
logging.disable(logging.CRITICAL)

from asn1crypto import pem, x509  # noqa: E402
from pyhanko.pdf_utils.incremental_writer import IncrementalPdfFileWriter  # noqa: E402
from pyhanko.pdf_utils.reader import PdfFileReader  # noqa: E402
from pyhanko.sign import signers  # noqa: E402
from pyhanko.sign.diff_analysis import ModificationLevel  # noqa: E402
from pyhanko.sign.fields import SigSeedSubFilter  # noqa: E402
from pyhanko.sign.validation import SignatureCoverageLevel, validate_pdf_signature  # noqa: E402
from pyhanko.sign.validation.ades import ades_basic_validation  # noqa: E402
from pyhanko.sign.validation.policy_decl import SignatureValidationSpec  # noqa: E402
from pyhanko_certvalidator.context import CertValidationPolicySpec, ValidationContext  # noqa: E402
from pyhanko_certvalidator.policy_decl import (  # noqa: E402
    CertRevTrustPolicy,
    RevocationCheckingPolicy,
    RevocationCheckingRule,
)
from pyhanko_certvalidator.registry import SimpleTrustManager  # noqa: E402

FIXTURES = os.path.join(HERE, "..", "..", "core", "testing", "src", "main", "assets", "papricot-fixtures")
ADB = os.path.join(os.environ.get("ANDROID_HOME", os.path.expanduser("~/Android/Sdk")), "platform-tools", "adb")
CORPUS = os.environ.get("PAPRICOT_CORPUS") or os.path.expanduser("~/papricot-corpus")
ON_DEVICE = "/data/local/tmp/papricot-signed"
ON_DEVICE_FROM_APP = "/data/local/tmp/papricot-signed-app"
PULLED = os.path.join(HERE, "..", "..", "build", "signed")
# Nearly every file SignedFilesTest writes, those of the corpus too: a run that wrote fewer has failed.
MIN_FILES = 200
MIN_FILES_FROM_APP = 2


def root_certificate():
    with open(os.path.join(FIXTURES, "certificates", "root.pem"), "rb") as f:
        return x509.Certificate.load(pem.unarmor(f.read())[2])


ROOT = root_certificate()
# There is no list of revoked certificates for the tests' authorities, as there is none without the network.
NO_REVOCATION = CertRevTrustPolicy(RevocationCheckingPolicy(
    ee_certificate_rule=RevocationCheckingRule.NO_CHECK, intermediate_ca_cert_rule=RevocationCheckingRule.NO_CHECK))


def attributes(signature):
    return {attribute["type"].native for attribute in signature.signer_info["signed_attrs"]}


def baseline_problems(signature, trust):
    """What keeps a signature from being a PAdES baseline B-B one."""
    problems = []
    if signature.sig_object["/SubFilter"] != "/ETSI.CAdES.detached":
        problems.append(f"is a {signature.sig_object['/SubFilter']} signature")
    if "/M" not in signature.sig_object:
        problems.append("does not state its time")
    found = attributes(signature)
    for needed in ("content_type", "message_digest", "signing_certificate_v2"):
        if needed not in found:
            problems.append(f"has no {needed} attribute")
    if "signing_time" in found:
        problems.append("has a signing_time attribute, which PAdES forbids")
    if trust:
        policy = CertValidationPolicySpec(trust_manager=SimpleTrustManager.build([ROOT]), revinfo_policy=NO_REVOCATION)
        result = asyncio.run(ades_basic_validation(
            signature.signed_data, SignatureValidationSpec(cert_validation_policy=policy),
            raw_digest=signature.compute_digest()))
        if result.ades_subindic.status.name != "PASSED":
            problems.append(f"does not pass the baseline check: {result.ades_subindic}")
    return problems


def signatures_in(data, password=None):
    reader = PdfFileReader(io.BytesIO(data), strict=False)
    if reader.encrypted:
        reader.decrypt(password or "")
    return reader.embedded_signatures


def validated(signature):
    context = ValidationContext(trust_roots=[ROOT], revocation_mode="soft-fail", allow_fetching=False)
    return validate_pdf_signature(signature, context)


def same_failure(data, error):
    try:
        signatures_in(data)
    except Exception as earlier:  # pylint: disable=broad-except
        return str(earlier) == str(error)
    return False


def sound_before(data, password):
    """How many signatures, from the first, the file had that were right before the app signed it; others stay as they were."""
    count = 0
    try:
        for signature in signatures_in(data, password):
            status = validated(signature)
            if not (status.intact and status.valid):
                break
            count += 1
    except Exception:  # pylint: disable=broad-except
        pass
    return count


def pyhanko_problems(data, expected, sound, before=None):
    """What pyHanko finds wrong; nothing for a damaged file of the corpus that it could not read [before] either."""
    try:
        found = signatures_in(data, expected.get("password"))
    except Exception as error:  # pylint: disable=broad-except
        if before is not None and same_failure(before, error):
            return []
        return [f"pyHanko cannot read it: {error}"]
    names = [signature.signer_cert.subject.native.get("common_name") for signature in found]
    if names[-len(expected["signers"]):] != expected["signers"]:
        return [f"signed by {names}, expected {expected['signers']}"]
    problems = []
    trust = expected.get("trusted", True)
    for place, signature in enumerate(found):
        who = f"signature {place + 1} ({names[place]})"
        ours = place >= len(found) - len(expected["signers"])
        if not ours and place >= sound:
            continue
        try:
            status = validated(signature)
        except Exception as error:  # pylint: disable=broad-except
            problems.append(f"{who} cannot be validated: {error}")
            continue
        if not status.intact or not status.valid:
            problems.append(f"{who} is broken")
        if ours and status.trusted != trust:
            problems.append(f"{who} is {'' if status.trusted else 'not '}trusted")
        last = place == len(found) - 1
        if last and status.coverage != SignatureCoverageLevel.ENTIRE_FILE:
            problems.append(f"{who} covers only {status.coverage.name}")
        if not last and status.modification_level not in (ModificationLevel.LTA_UPDATES, ModificationLevel.FORM_FILLING):
            problems.append(f"{who}: what came after is {status.modification_level}")
        if ours:
            problems += [f"{who} {problem}" for problem in baseline_problems(signature, trust)]
    return problems


def pdfsig_problems(path, count, password=None):
    unlock = ["-upw", password] if password else []
    out = subprocess.run(["pdfsig", "-nocert", *unlock, path], stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True).stdout
    valid = len(re.findall(r"Signature Validation: Signature is Valid\.", out))
    problems = []
    if valid < count:
        problems.append(f"pdfsig calls {valid} signatures valid, not {count}")
    if "Total document signed" not in out:
        problems.append("pdfsig finds no signature over the whole document")
    return problems


def qpdf_status(data_or_path, password=None):
    """0 if qpdf finds nothing wrong with a file, 3 for warnings, 2 for errors."""
    unlock = [f"--password={password}"] if password else []
    return subprocess.run(["qpdf", "--check", *unlock, data_or_path], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL).returncode


# From the best to the worst that qpdf says.
QPDF_ORDER = (0, 3, 2)


def content_problems(data, expected):
    """What the last signature of [data] and its fields say other than [expected]."""
    if "values" not in expected and "reason" not in expected:
        return []
    reader = PdfFileReader(io.BytesIO(data), strict=False)
    problems = []
    reason = reader.embedded_signatures[-1].sig_object.get("/Reason")
    if "reason" in expected and str(reason) != expected["reason"]:
        problems.append(f"gives the reason {reason}, not {expected['reason']}")
    for name, value in expected.get("values", {}).items():
        found = [str(field.get("/V")) for each, field in fields_in(reader.root["/AcroForm"]["/Fields"]) if each == name]
        if found != [value]:
            problems.append(f"holds {found} in {name}, not {value}")
    return problems


def fields_in(fields, above=""):
    for each in fields:
        field = each.get_object()
        name = above + ("." if above and "/T" in field else "") + str(field.get("/T", ""))
        yield name, field
        yield from fields_in(field.get("/Kids", []), name)


def check_file(path, expected, original=None, corpus_file=None):
    with open(path, "rb") as f:
        data = f.read()
    password = expected.get("password")
    problems = []
    before = qpdf_status(corpus_file) if corpus_file else 0
    after = qpdf_status(path, password)
    if QPDF_ORDER.index(after) > QPDF_ORDER.index(before):
        problems.append(f"qpdf finds more wrong with it than before: {after}, not {before}")
    if original is not None and not data.startswith(original):
        problems.append("does not begin with the file it was before")
    earlier = original
    if corpus_file:
        with open(corpus_file, "rb") as f:
            earlier = f.read()
    sound = sound_before(earlier, password) if earlier else 0
    # What is before the last signature may hold some of those the app made.
    least = max(sound, len(expected["signers"])) if not corpus_file else sound + 1
    return problems + content_problems(data, expected) + pdfsig_problems(path, least, password) + pyhanko_problems(
        data, expected, sound, earlier if corpus_file else None)


def signed(data, certificate, subfilter=SigSeedSubFilter.PADES, field="Signed"):
    signer = signers.SimpleSigner.load_pkcs12(os.path.join(FIXTURES, "certificates", certificate), passphrase=b"papricot")
    metadata = signers.PdfSignatureMetadata(field_name=field, subfilter=subfilter)
    return signers.sign_pdf(IncrementalPdfFileWriter(io.BytesIO(data)), metadata, signer=signer).getvalue()


def self_test(work):
    """Whether the check accepts good signatures and rejects each kind of bad one; returns what it got wrong."""
    with open(os.path.join(FIXTURES, "smoke.pdf"), "rb") as f:
        plain = f.read()
    ana = {"signers": ["Ana Pop"]}
    once = signed(plain, "rsa.p12")
    changed = bytearray(once)
    changed[plain.index(b"/MediaBox") + 11] ^= 1
    cases = {
        "a good signature": (once, ana, True),
        "two good signatures": (signed(once, "ec.p12", field="Second"), {"signers": ["Ana Pop", "Dan Stan"]}, True),
        "a document changed under its signature": (bytes(changed), ana, False),
        "a signature by another": (signed(plain, "ec.p12"), ana, False),
        "an old kind of signature": (signed(plain, "rsa.p12", SigSeedSubFilter.ADOBE_PKCS7_DETACHED), ana, False),
        "an expired certificate": (signed(plain, "expired.p12"), {"signers": ["Old Stamp"]}, False),
        "bytes after the last signature": (once + b"\n% more\n", ana, False),
        "no signature": (plain, ana, False),
    }
    wrong = []
    for name, (data, expected, good) in cases.items():
        path = os.path.join(work, "case.pdf")
        with open(path, "wb") as f:
            f.write(data)
        problems = check_file(path, expected, plain)
        if bool(problems) == good:
            wrong.append(f"{name}: {problems or 'accepted'}")
    return wrong


def devices():
    out = subprocess.run([ADB, "devices"], stdout=subprocess.PIPE, text=True, check=True).stdout
    return [line.split()[0] for line in out.splitlines()[1:] if line.strip().endswith("\tdevice")]


def pull(serial, on_device, name):
    target = os.path.join(PULLED, name)
    shutil.rmtree(target, ignore_errors=True)
    os.makedirs(os.path.dirname(target), exist_ok=True)
    result = subprocess.run([ADB, "-s", serial, "pull", on_device, target], stdout=subprocess.DEVNULL,
                            stderr=subprocess.DEVNULL)
    return target if result.returncode == 0 and os.path.isdir(target) else None


def check_one(folder, file):
    with open(os.path.join(folder, file[:-4] + ".json")) as f:
        expected = json.load(f)
    before = os.path.join(folder, file[:-4] + ".before")
    original = None
    if "original" in expected:
        before = os.path.join(CORPUS, expected["original"])
    if os.path.exists(before):
        with open(before, "rb") as f:
            original = f.read()
    corpus_file = os.path.join(CORPUS, expected["corpus"]) if "corpus" in expected else None
    path = os.path.join(folder, file)
    return check_file(path, expected, original, corpus_file) + drawn_problems(path, expected, original, corpus_file)


def drawn_problems(path, expected, original, corpus_file):
    """
    What Poppler, Ghostscript, PDFium and pdf.js draw otherwise than the file before it was signed, but for the signature.
    A file edited before it was signed shows more, which check-filled.py looks at; one with a password or repaired has
    nothing to compare it with.
    """
    if "password" in expected or "edited" in expected or "values" in expected:
        return []
    if corpus_file:
        return validate_signed(corpus_file, path)
    if original is None:
        return []
    with tempfile.TemporaryDirectory() as work:
        # Named as a PDF, as Ubuntu lets qpdf read no other file.
        before = os.path.join(work, "before.pdf")
        with open(before, "wb") as f:
            f.write(original)
        return validate_signed(before, path)


def check_folder(name, folder, least=MIN_FILES, test="SignedFilesTest"):
    files = sorted(f for f in os.listdir(folder) if f.endswith(".pdf")) if folder else []
    if len(files) < least:
        print(f"FAIL  {name}: {len(files)} files signed, expected {least} (did {test} run?)")
        return False
    bad = 0
    with ProcessPoolExecutor(max_workers=4) as workers:
        for file, problems in zip(files, workers.map(check_one, [folder] * len(files), files, chunksize=4)):
            for problem in problems:
                bad += 1
                print(f"FAIL  {name}: {file} {problem}")
    if not bad:
        print(f"OK    {name}: {len(files)} signed files valid in pdfsig and pyHanko, PAdES B-B, and drawn alike in four readers")
    return not bad


def main(args):
    if len(args) > 1:
        print(__doc__)
        return 2
    with tempfile.TemporaryDirectory() as work:
        wrong = self_test(work)
    if wrong:
        for problem in wrong:
            print(f"FAIL  self-test: {problem}")
        return 1
    print("OK    self-test: good signatures accepted; broken, foreign, old, expired and partial ones rejected")
    if args:
        return 0 if check_folder(args[0], args[0]) else 1
    serials = devices()
    if not serials:
        print("FAIL  no device connected")
        return 1
    results = [check_folder(serial, pull(serial, ON_DEVICE, serial)) for serial in serials]
    for serial in serials:
        folder = pull(serial, ON_DEVICE_FROM_APP, f"{serial}-app")
        results.append(check_folder(f"{serial}, through the app", folder, MIN_FILES_FROM_APP,
                                    "SignFormEndToEndTest and CertificatesEndToEndTest"))
    return 0 if all(results) else 1


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
