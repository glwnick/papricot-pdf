#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 The Papricot Authors
# SPDX-License-Identifier: AGPL-3.0-or-later
"""Searches the documents CorpusHiddenDataTest took hidden data out of on each connected device
(docs/adr/0075-removing-hidden-data.md) for what was to go, in every object of the file, used or not, with its streams
uncompressed.

Of hidden.pdf there is a copy without each kind of data: none of that kind's texts may be in it, and all other kinds must; the
one HiddenDataEndToEndTest saved through the app has comments and links left. The corpus files are left with those only: none may have a script, a file, a thumbnail, details, what apps keep for
themselves or an earlier version, and Poppler must draw their first pages as it draws the original's.

Usage: check-sanitized.py [--corpus FOLDER]   (devices from `adb devices`; run after the device tests)
With --corpus, checks the pulled FOLDER instead.
"""

import concurrent.futures
import json
import os
import re
import subprocess
import sys
import tempfile

HERE = os.path.dirname(os.path.abspath(__file__))
PROJECT = os.path.dirname(os.path.dirname(HERE))
ADB = os.path.join(os.environ.get("ANDROID_HOME") or os.path.expanduser("~/Android/Sdk"), "platform-tools", "adb")
CORPUS = os.path.expanduser("~/papricot-corpus")
HIDDEN = os.path.join(PROJECT, "core/testing/src/main/assets/papricot-fixtures/hidden.pdf")
DIFFERENCES = os.path.join(HERE, "sanitized-known-differences.tsv")
ON_DEVICE = "/data/local/tmp/papricot-hidden"
ON_DEVICE_BY_APP = "/data/local/tmp/papricot-hidden-app"
KINDS = "kinds"
BY_APP = "app"
MIN_FILES = 100
PAGES = 3
RESOLUTION = 40

# The marks of hidden.pdf that each kind of the app's takes away.
MARKS = {
    "Details": "details", "Scripts": "scripts", "Attachments": "attachments", "Layers": "layers", "Thumbnails": "thumbnails",
    "PrivateData": "private", "EarlierVersions": "versions", "Comments": "comments", "Links": "links",
}

# How far a pixel may be from the original's, as text is laid out anew where something was taken out before it, and how many may be further.
TOLERANCE = 48
MAX_SHARE = 0.001

# qpdf's exit code for a file it warns of, as it does of many corpus files before too.
WARNINGS = 3


def run(*command):
    return subprocess.run(command, stdout=subprocess.PIPE, stderr=subprocess.PIPE, timeout=300)


def contents_of(path):
    """Every byte of the file, and every object with its streams uncompressed, whether or not anything refers to it."""
    with open(path, "rb") as file:
        raw = file.read()
    with tempfile.NamedTemporaryFile(suffix=".pdf") as plain:
        result = run("qpdf", "--qdf", "--object-streams=disable", "--decode-level=all", "--preserve-unreferenced", path, plain.name)
        if result.returncode not in (0, WARNINGS):
            return None
        return raw + b"\n" + plain.read()


def marks_in(path):
    contents = contents_of(path)
    if contents is None:
        return None
    # A text may be written in UTF-16, or as hexadecimal digits, too.
    forms = {name: b"Secret-" + name.encode() for name in MARKS.values()}
    found = set()
    for name, mark in forms.items():
        wide = b"".join(b"\0" + bytes([byte]) for byte in mark)
        if any(form in contents or form.hex().encode() in contents.lower() for form in (mark, wide)):
            found.add(name)
    return found


def problems_by_kind(folder):
    problems = []
    if marks_in(HIDDEN) != set(MARKS.values()):
        problems.append("hidden.pdf itself does not have every mark")
    everything = set(MARKS.values())
    # What goes with each kind: an earlier version holds all that went, so it goes with anything.
    copies = {os.path.join(KINDS, name + ".pdf"): {mark, "versions"} for name, mark in MARKS.items()}
    copies[os.path.join(KINDS, "All.pdf")] = everything
    copies[os.path.join(BY_APP, "saved.pdf")] = everything - {"comments", "links"}
    for name, gone in copies.items():
        path = os.path.join(folder, name)
        found = marks_in(path) if os.path.isfile(path) else None
        if found is None:
            problems.append(f"{name} is missing or damaged")
            continue
        problems += [f"{name}: still has {mark}" for mark in sorted(found & gone)]
        problems += [f"{name}: lost {mark}" for mark in sorted(everything - gone - found)]
        if run("qpdf", "--check", path).returncode != 0:
            problems.append(f"{name}: qpdf finds it damaged")
    return problems


def dictionaries(value):
    if isinstance(value, dict):
        yield value
        for item in value.values():
            yield from dictionaries(item)
    elif isinstance(value, list):
        for item in value:
            yield from dictionaries(item)


def left_in(path):
    """What the file still has that was to go."""
    result = run("qpdf", "--json=2", "--json-key=qpdf", path)
    if result.returncode not in (0, WARNINGS):
        return ["qpdf cannot read it"]
    objects = json.loads(result.stdout)["qpdf"][1]

    def resolved(value):
        found = objects.get(f"obj:{value}") if isinstance(value, str) else None
        return found.get("value", found.get("stream", {}).get("dict")) if found else value

    left = set()
    trailer = objects["trailer"]["value"]
    if resolved(trailer.get("/Info")) not in (None, {}):
        left.add("document information")
    root = resolved(trailer["/Root"])
    names = resolved(root.get("/Names")) or {}
    left |= {f"/Names {key}" for key in ("/JavaScript", "/EmbeddedFiles", "/IDS", "/URLS") if key in names}
    left |= {key for key in ("/Collection", "/SpiderInfo") if key in root}
    # The parts of an XFA form are called files too, though they are attached to nothing.
    form = resolved(root.get("/AcroForm")) or {}
    xfa = resolved(form.get("/XFA"))
    parts = {f"obj:{part}" for part in (xfa if isinstance(xfa, list) else [form.get("/XFA")])}
    for name, one in objects.items():
        held = one["stream"]["dict"] if "stream" in one else one.get("value")
        for entry in dictionaries(held):
            if entry.get("/S") == "/JavaScript":
                left.add("a script")
            if entry.get("/Type") == "/EmbeddedFile" and name not in parts or "/EF" in entry or entry.get("/Subtype") == "/FileAttachment":
                left.add("a file")
            if entry.get("/Type") == "/Page" and "/Thumb" in entry:
                left.add("a thumbnail")
            if "/PieceInfo" in entry:
                left.add("what an app keeps")
            metadata = entry.get("/Metadata")
            if isinstance(metadata, str) and "stream" in objects.get(f"obj:{metadata}", {}):
                left.add("metadata")
    with open(path, "rb") as file:
        if len(re.findall(rb"[\r\n]startxref\s+\d+\s+%%EOF", file.read())) != 1:
            left.add("an earlier version")
    return sorted(left)


def drawn(path):
    """The first pages as Poppler draws them, in gray, each with its size."""
    with tempfile.TemporaryDirectory() as folder:
        run("pdftoppm", "-gray", "-r", str(RESOLUTION), "-l", str(PAGES), path, os.path.join(folder, "page"))
        pages = []
        for name in sorted(os.listdir(folder)):
            with open(os.path.join(folder, name), "rb") as file:
                header, size, _, pixels = file.read().split(b"\n", 3)
            pages.append((header, size, pixels))
        return pages


def differences(original, path):
    before, after = drawn(original), drawn(path)
    if len(before) != len(after):
        return [f"Poppler draws {len(after)} pages of it, not {len(before)}"]
    problems = []
    for number, (old, new) in enumerate(zip(before, after), 1):
        if old[:2] != new[:2]:
            problems.append(f"page {number} has another size")
        elif old[2] != new[2]:
            far = sum(abs(a - b) > TOLERANCE for a, b in zip(old[2], new[2]))
            if far > MAX_SHARE * len(old[2]):
                problems.append(f"page {number} looks different in Poppler ({far} of {len(old[2])} pixels)")
    return problems


def problems_of(folder, name, known):
    path = os.path.join(folder, name)
    original = os.path.join(CORPUS, name)
    problems = ["still has " + left for left in left_in(path)]
    with open(original, "rb") as file:
        has_pins = b"/FileAttachment" in file.read()
    # The pin of a file on a page goes with the file.
    if not has_pins:
        problems += differences(original, path)
    return [] if name in known and problems else [f"{name}: {problem}" for problem in problems]


def known_differences():
    with open(DIFFERENCES, encoding="utf-8") as file:
        return {line.split("\t")[0] for line in file if line.strip() and not line.startswith("#")}


def problems_in(folder):
    names = sorted(os.path.relpath(os.path.join(at, name), folder)
                   for at, _, all_names in os.walk(folder) for name in all_names if name.endswith(".pdf"))
    names = [name for name in names if not name.startswith((KINDS + os.sep, BY_APP + os.sep))]
    problems = problems_by_kind(folder)
    if len(names) < MIN_FILES:
        problems.append(f"only {len(names)} files")
    known = known_differences()
    with concurrent.futures.ProcessPoolExecutor(6) as pool:
        for found in pool.map(problems_of, [folder] * len(names), names, [known] * len(names), chunksize=4):
            problems += found
    return problems, len(names)


def main(arguments):
    if arguments[:1] == ["--corpus"] and len(arguments) == 2:
        return report({arguments[1]: arguments[1]})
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
            run(ADB, "-s", serial, "pull", ON_DEVICE_BY_APP, os.path.join(folder, BY_APP))
            folders[serial] = folder
        return report(folders)


def report(folders):
    failed = False
    for name, folder in folders.items():
        problems, count = problems_in(folder)
        failed |= bool(problems)
        for problem in problems:
            print(f"      {problem}")
        print(f"{'FAIL' if problems else 'OK  '}  {name}: hidden data is gone from {count} corpus files and from hidden.pdf")
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
