#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 The Papricot Authors
# SPDX-License-Identifier: AGPL-3.0-or-later
"""Checks the documents whose details DocumentDetailsEndToEndTest changed through the app on each connected device
(docs/adr/0073-tools-and-document-details.md): pdfinfo and qpdf must read the new title, author, subject and keywords, in the
document information and in the XMP, which is added where a document had none, and qpdf must find nothing wrong with the file.

Usage: check-details.py   (devices from `adb devices`; run after the device tests)
"""

import json
import os
import subprocess
import sys
import tempfile
import xml.etree.ElementTree as ElementTree

ADB = os.path.join(os.environ.get("ANDROID_HOME") or os.path.expanduser("~/Android/Sdk"), "platform-tools", "adb")
ON_DEVICE = "/data/local/tmp/papricot-details"

# What the test typed.
DETAILS = {
    "Title": "דוח שנתי 📚 2026",
    "Author": "Zoë O’Brien & <נועה>",
    "Subject": "ملخص \"الأرقام\"",
    "Keywords": "report, תקציב, 予算",
}

# One had no XMP before, the other had.
FILES = ("information.pdf", "xmp.pdf")

RDF = "{http://www.w3.org/1999/02/22-rdf-syntax-ns#}"
DC = "{http://purl.org/dc/elements/1.1/}"
PDF = "{http://ns.adobe.com/pdf/1.3/}"
XMP_NAMES = {"Title": DC + "title", "Author": DC + "creator", "Subject": DC + "description", "Keywords": PDF + "Keywords"}


def run(*command):
    return subprocess.run(command, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, timeout=60)


def by_pdfinfo(path):
    lines = run("pdfinfo", "-enc", "UTF-8", path).stdout.decode("utf-8").splitlines()
    return {name: value.strip() for name, _, value in (line.partition(":") for line in lines) if name in DETAILS}


def by_qpdf(path):
    objects = json.loads(run("qpdf", "--json=2", "--json-key=qpdf", path).stdout)["qpdf"][1]
    information = objects["trailer"]["value"].get("/Info")
    if isinstance(information, str):
        information = objects[f"obj:{information}"]["value"]
    # Version 2 of qpdf's JSON marks texts with "u:", and those that are none with "b:".
    return {name: information.get("/" + name, "").removeprefix("u:") for name in DETAILS}


def by_xmp(path):
    metadata = run("pdfinfo", "-meta", path).stdout.strip()
    if not metadata:
        return None
    root = ElementTree.fromstring(metadata)
    said = {}
    for name, tag in XMP_NAMES.items():
        for description in root.iter(RDF + "Description"):
            element = description.find(tag)
            if element is not None:
                items = [item.text for item in element.iter(RDF + "li")]
                said[name] = items[0] if len(items) == 1 else (element.text if not items else items)
            elif tag in description.attrib:
                said[name] = description.attrib[tag]
    return said


def problems_of(path):
    problems = []
    check = run("qpdf", "--check", path)
    if check.returncode != 0:
        problems.append("qpdf finds it damaged: " + check.stdout.decode("utf-8", "replace").strip().splitlines()[-1])
    for reader, said in (("pdfinfo", by_pdfinfo(path)), ("qpdf", by_qpdf(path))):
        if said != DETAILS:
            problems.append(f"{reader} reads {said}")
    said = by_xmp(path)
    if said != DETAILS:
        problems.append("it has no XMP" if said is None else f"its XMP says {said}")
    return problems


def problems_on(serial, folder):
    if run(ADB, "-s", serial, "pull", ON_DEVICE, folder).returncode != 0:
        return ["it left no documents"]
    problems = []
    for name in FILES:
        path = os.path.join(folder, os.path.basename(ON_DEVICE), name)
        if os.path.isfile(path):
            problems += [f"{name}: {problem}" for problem in problems_of(path)]
        else:
            problems.append(f"{name} is missing")
    return problems


def main():
    listed = run(ADB, "devices").stdout.decode().splitlines()[1:]
    serials = [line.split()[0] for line in listed if line.endswith("\tdevice")]
    if not serials:
        sys.exit("FAIL: no device is connected")
    failed = False
    for serial in serials:
        with tempfile.TemporaryDirectory() as folder:
            problems = problems_on(serial, folder)
        failed |= bool(problems)
        print(f"{'FAIL' if problems else 'OK  '}  {serial}: {'; '.join(problems) or 'other readers read the details typed'}")
    sys.exit(1 if failed else 0)


if __name__ == "__main__":
    main()
