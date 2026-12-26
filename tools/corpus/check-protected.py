#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 The Papricot Authors
# SPDX-License-Identifier: AGPL-3.0-or-later
"""Checks the documents CorpusProtectionTest gave new passwords and AES-256 on each connected device
(docs/adr/0074-password-protection.md): qpdf, Poppler, PDFium and pdf.js must open each with both its passwords and read in it
what they read in the original, and with a wrong one none of them may; qpdf must find AES-256, what a reader may not do, and
nothing wrong with the file.

Usage: check-protected.py [--corpus FOLDER]   (devices from `adb devices`; run after the device tests)
With --corpus, checks the pulled FOLDER instead.
"""

import concurrent.futures
import json
import os
import subprocess
import sys
import tempfile

HERE = os.path.dirname(os.path.abspath(__file__))
PROJECT = os.path.dirname(os.path.dirname(HERE))
ADB = os.path.join(os.environ.get("ANDROID_HOME") or os.path.expanduser("~/Android/Sdk"), "platform-tools", "adb")
CORPUS = os.path.expanduser("~/papricot-corpus")
PDFJS = os.path.join(os.environ.get("PAPRICOT_INTEROP") or os.path.expanduser("~/papricot-interop"), "pdfjs")
SMOKE = os.path.join(PROJECT, "core/testing/src/main/assets/papricot-fixtures/smoke.pdf")
ON_DEVICE = "/data/local/tmp/papricot-protected"
PAGES = 5
MIN_FILES = 50
WRONG = "not the password"

# qpdf's exit code for a file it warns of, as it does of many corpus files before they are protected too.
WARNINGS = 3


def run(*command, **options):
    return subprocess.run(command, stdout=subprocess.PIPE, stderr=subprocess.PIPE, timeout=300, **options)


def by_poppler(wanted):
    texts = []
    for one in wanted:
        # The owner's password and the other are given apart; with a wrong one Poppler tries the other.
        given = [part for option in ("-upw", "-opw") for part in (option, one["password"])] if one["password"] else []
        result = run("pdftotext", "-l", str(PAGES), *given, one["path"], "-")
        texts.append(result.stdout.decode("utf-8", "replace") if result.returncode == 0 else None)
    return texts


def by_script(*command):
    def read(wanted):
        result = run(*command, input=json.dumps(wanted).encode())
        if result.returncode != 0:
            sys.exit(f"FAIL: {command[1]}: {result.stderr.decode('utf-8', 'replace')}")
        return json.loads(result.stdout)
    return read


READERS = {
    "Poppler": by_poppler,
    "PDFium": by_script("python3", "-I", os.path.join(PROJECT, "tools/interop/text-pdfium.py"), str(PAGES)),
    "pdf.js": by_script("node", os.path.join(PROJECT, "tools/interop/text-pdfjs.mjs"), PDFJS, str(PAGES)),
}


def problems_by_qpdf(path, said):
    problems = []
    for name in ("open", "owner"):
        shown = run("qpdf", f"--password={said[name]}", "--show-encryption", path)
        text = shown.stdout.decode("utf-8", "replace")
        if shown.returncode not in (0, WARNINGS):
            problems.append(f"qpdf does not open it with the {name} password")
            continue
        wanted = ["R = 6", "stream encryption method: AESv3", "string encryption method: AESv3", "modify document assembly: not allowed",
                  "modify other: not allowed", "extract for any purpose: allowed", "print high resolution: allowed"]
        problems += [f"qpdf does not say {want!r}" for want in wanted if want not in text]
    if run("qpdf", f"--password={WRONG}", "--show-npages", path).returncode == 0:
        problems.append("qpdf opens it with a wrong password")
    check = run("qpdf", f"--password={said['open']}", "--check", path)
    if check.returncode not in (0, WARNINGS):
        problems.append("qpdf finds it damaged: " + check.stderr.decode("utf-8", "replace").strip().splitlines()[-1])
    return problems


def original_of(name):
    return SMOKE if name.startswith("characters/") else os.path.join(CORPUS, name)


def problems_in(folder):
    names = sorted(os.path.relpath(os.path.join(at, name), folder)
                   for at, _, all_names in os.walk(folder) for name in all_names if name.endswith(".pdf"))
    problems = [f"only {len(names)} files"] if len(names) < MIN_FILES else []
    said = {}
    for name in names:
        with open(os.path.join(folder, name.removesuffix(".pdf") + ".json"), encoding="utf-8") as described:
            said[name] = json.load(described)

    def wanted(password, original=False):
        return [{"path": original_of(name) if original else os.path.join(folder, name), "password": password(said[name])} for name in names]

    asked = {
        "before": wanted(lambda one: one["before"], original=True),
        "open": wanted(lambda one: one["open"]),
        "owner": wanted(lambda one: one["owner"]),
        "wrong": wanted(lambda one: WRONG),
    }
    with concurrent.futures.ThreadPoolExecutor(6) as pool:
        texts = {(reader, how): pool.submit(read, files) for reader, read in READERS.items() for how, files in asked.items()}
        checked = [pool.submit(problems_by_qpdf, os.path.join(folder, name), said[name]) for name in names]
        for index, name in enumerate(names):
            problems += [f"{name}: {problem}" for problem in checked[index].result()]
            for reader in READERS:
                read = {how: texts[reader, how].result()[index] for how in asked}
                if read["wrong"] is not None:
                    problems.append(f"{name}: {reader} opens it with a wrong password")
                for how in ("open", "owner"):
                    if read[how] is None:
                        problems.append(f"{name}: {reader} does not open it with the {how} password")
                    elif read["before"] is not None and read[how] != read["before"]:
                        problems.append(f"{name}: {reader} reads something else in it")
    return problems, len(names)


def main(arguments):
    if arguments[:1] == ["--corpus"] and len(arguments) == 2:
        folders = {arguments[1]: arguments[1]}
        return report(folders)
    if arguments:
        print(__doc__)
        return 2
    listed = run(ADB, "devices").stdout.decode().splitlines()[1:]
    serials = [line.split()[0] for line in listed if line.endswith("\tdevice")]
    if not serials:
        sys.exit("FAIL: no device is connected")
    with tempfile.TemporaryDirectory() as root:
        folders = {}
        for serial in serials:
            folder = os.path.join(root, serial)
            if run(ADB, "-s", serial, "pull", ON_DEVICE, folder).returncode != 0:
                sys.exit(f"FAIL: {serial}: it left no documents")
            folders[serial] = folder
        return report(folders)


def report(folders):
    failed = False
    for name, folder in folders.items():
        problems, count = problems_in(folder)
        failed |= bool(problems)
        for problem in problems:
            print(f"      {problem}")
        print(f"{'FAIL' if problems else 'OK  '}  {name}: {count} files opened with both passwords in four readers")
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
