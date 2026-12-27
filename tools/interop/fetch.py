#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 The Papricot Authors
# SPDX-License-Identifier: AGPL-3.0-or-later
"""Downloads the tools the round-trip checks use besides Poppler and Ghostscript, and verifies them.

  - PDFium, as Chrome draws PDFs, through pypdfium2: its wheel, checked against the sha256 below, unpacked (it needs no
    pip: Python code that loads the PDFium library it carries);
  - pdf.js, as Firefox draws PDFs, with the canvas it draws on in Node: installed by `npm ci` from package-lock.json,
    whose integrity hashes npm checks, with no install scripts run;
  - pyHanko, which validates digital signatures: its wheel and those it needs, listed with their sha256 in pyhanko.json,
    unpacked into one folder (they fit Python 3.14 on x86-64 Linux);
  - veraPDF, which tells whether a document is made for archives (PDF/A): one jar, checked against the sha256 below, which
    needs Java 11 or later.

All go to $PAPRICOT_INTEROP, or ~/papricot-interop, outside the source tree. Running it again only checks what is there
and fetches what is missing or does not match.

Usage:
  fetch.py             download what is missing, verify everything
  fetch.py --verify    verify only; never download
"""

import hashlib
import json
import os
import shutil
import subprocess
import sys
import tempfile
import urllib.request
import zipfile

HERE = os.path.dirname(os.path.abspath(__file__))

PYPDFIUM2_VERSION = "5.15.2"
PYPDFIUM2_WHEEL = f"pypdfium2-{PYPDFIUM2_VERSION}-py3-none-manylinux_2_17_x86_64.manylinux2014_x86_64.whl"
PYPDFIUM2_URL = f"https://files.pythonhosted.org/packages/py3/p/pypdfium2/{PYPDFIUM2_WHEEL}"
PYPDFIUM2_SHA256 = "dc31aea5b0fb9fefc9b537a65f4113980b2c40798445736a7e6565bc85161e37"
VERAPDF_VERSION = "1.28.2"
VERAPDF_JAR = {
    "file": f"greenfield-apps-{VERAPDF_VERSION}.jar",
    "url": f"https://repo1.maven.org/maven2/org/verapdf/apps/greenfield-apps/{VERAPDF_VERSION}/greenfield-apps-{VERAPDF_VERSION}.jar",
    "sha256": "687d4d8bcfec48c9f7e931cf78ed061f1eeccfba55d4cdc000ba9b4d8aa46ce6",
}
# The canvas pdf.js draws on, built for this machine.
NODE_PACKAGES = ("pdfjs-dist", "@napi-rs/canvas", "@napi-rs/canvas-linux-x64-gnu")


def interop_dir():
    return os.environ.get("PAPRICOT_INTEROP") or os.path.expanduser("~/papricot-interop")


def pypdfium2_dir():
    """Where pypdfium2 is unpacked: put it first on sys.path to import it."""
    return os.path.join(interop_dir(), f"pypdfium2-{PYPDFIUM2_VERSION}")


def pdfjs_dir():
    """The Node project holding pdf.js: node_modules is in it."""
    return os.path.join(interop_dir(), "pdfjs")


def sha256(path):
    digest = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            digest.update(chunk)
    return digest.hexdigest()


def pyhanko():
    with open(os.path.join(HERE, "pyhanko.json")) as f:
        return json.load(f)


def pyhanko_dir():
    """Where pyHanko and what it needs are unpacked: put it first on sys.path to import it."""
    return os.path.join(interop_dir(), f"pyhanko-{pyhanko()['version']}")


def verapdf_command():
    """What starts veraPDF; its options and files follow."""
    return ["java", "-cp", wheel_path(VERAPDF_JAR), "org.verapdf.apps.GreenfieldCliWrapper"]


def pypdfium2_wheels():
    return [{"file": PYPDFIUM2_WHEEL, "url": PYPDFIUM2_URL, "sha256": PYPDFIUM2_SHA256}]


def wheel_path(wheel):
    return os.path.join(interop_dir(), wheel["file"])


def wheel_ok(wheel):
    return os.path.isfile(wheel_path(wheel)) and sha256(wheel_path(wheel)) == wheel["sha256"]


def unpacked_ok(wheels, folder):
    """The wheels match their checksums, and what was unpacked from them is in folder, file by file at the wheels' sizes."""
    if not all(wheel_ok(wheel) for wheel in wheels):
        return False
    for wheel in wheels:
        with zipfile.ZipFile(wheel_path(wheel)) as archive:
            for entry in archive.infolist():
                path = os.path.join(folder, entry.filename)
                if not entry.is_dir() and (not os.path.isfile(path) or os.path.getsize(path) != entry.file_size):
                    return False
    return True


def download(wheels):
    """Downloads the wheels, or other files, that are missing."""
    os.makedirs(interop_dir(), exist_ok=True)
    for wheel in wheels:
        if not wheel_ok(wheel):
            partial = wheel_path(wheel) + ".part"
            with urllib.request.urlopen(wheel["url"], timeout=120) as response, open(partial, "wb") as out:
                shutil.copyfileobj(response, out)
            if sha256(partial) != wheel["sha256"]:
                os.remove(partial)
                raise SystemExit(f"FAIL  {wheel['file']} does not match its checksum")
            os.replace(partial, wheel_path(wheel))


def fetch_wheels(wheels, folder):
    """Downloads the wheels that are missing and unpacks them all into folder."""
    download(wheels)
    shutil.rmtree(folder, ignore_errors=True)
    unpacking = tempfile.mkdtemp(prefix="unpacking-", dir=interop_dir())
    for wheel in wheels:
        with zipfile.ZipFile(wheel_path(wheel)) as archive:
            for entry in archive.infolist():
                # A wheel's paths stay inside the folder it is unpacked into.
                target = os.path.realpath(os.path.join(unpacking, entry.filename))
                if not target.startswith(os.path.realpath(unpacking) + os.sep):
                    raise SystemExit(f"FAIL  {wheel['file']} has a path outside it: {entry.filename}")
            archive.extractall(unpacking)
    os.replace(unpacking, folder)


def installed_version(package):
    try:
        with open(os.path.join(pdfjs_dir(), "node_modules", package, "package.json")) as f:
            return json.load(f).get("version")
    except (OSError, ValueError):
        return None


def pdfjs_ok():
    with open(os.path.join(HERE, "package-lock.json")) as f:
        locked = json.load(f)["packages"]
    for name in ("package.json", "package-lock.json"):
        copy = os.path.join(pdfjs_dir(), name)
        if not os.path.isfile(copy) or sha256(copy) != sha256(os.path.join(HERE, name)):
            return False
    return all(installed_version(p) == locked[f"node_modules/{p}"]["version"] for p in NODE_PACKAGES)


def fetch_pdfjs():
    os.makedirs(pdfjs_dir(), exist_ok=True)
    for name in ("package.json", "package-lock.json"):
        shutil.copyfile(os.path.join(HERE, name), os.path.join(pdfjs_dir(), name))
    subprocess.run(["npm", "ci", "--ignore-scripts", "--no-audit", "--no-fund", "--omit=dev"], cwd=pdfjs_dir(), check=True,
                   stdout=subprocess.DEVNULL)


def main(args):
    verify_only = args == ["--verify"]
    if args and not verify_only:
        print(__doc__)
        return 2
    problems = []
    tools = (
        ("pypdfium2", lambda: unpacked_ok(pypdfium2_wheels(), pypdfium2_dir()), lambda: fetch_wheels(pypdfium2_wheels(), pypdfium2_dir())),
        ("pdf.js", pdfjs_ok, fetch_pdfjs),
        ("pyHanko", lambda: unpacked_ok(pyhanko()["wheels"], pyhanko_dir()), lambda: fetch_wheels(pyhanko()["wheels"], pyhanko_dir())),
        ("veraPDF", lambda: wheel_ok(VERAPDF_JAR), lambda: download([VERAPDF_JAR])),
    )
    for name, ok, fetch in tools:
        if not ok() and not verify_only:
            fetch()
        if not ok():
            problems.append(name)
    if problems:
        hint = "run python3 -I tools/interop/fetch.py" if verify_only else "the download did not match"
        print(f"FAIL  missing or changed in {interop_dir()}: {', '.join(problems)} ({hint})")
        return 1
    print(f"OK    pypdfium2 {PYPDFIUM2_VERSION}, pdf.js, pyHanko {pyhanko()['version']} and veraPDF {VERAPDF_VERSION} in {interop_dir()}")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
