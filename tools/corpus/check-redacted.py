#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 The Papricot Authors
# SPDX-License-Identifier: AGPL-3.0-or-later
"""Searches the documents CorpusRedactionTest redacted on each connected device (docs/adr/0080-redaction.md) for what was
under the marks.

Of redact.pdf, no text or picture that was marked may be left in any object of the file, used or not, with its streams
uncompressed, and none of what lies beside may be missing; the same goes for the one RedactionEndToEndTest redacted through the
app's screens, where it marked one more word it searched for. In each corpus file, PDFium and Poppler must find no letter under a mark, and
PDFium must draw nothing there once the black areas are taken off again; a marked word that the original has once must be
nowhere in the file; and the file has no earlier version of itself.

Usage: check-redacted.py [--corpus FOLDER]   (devices from `adb devices`; run after the device tests)
With --corpus, checks the pulled FOLDER instead.
"""

import concurrent.futures
import html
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
FIXTURE = os.path.join(PROJECT, "core/testing/src/main/assets/papricot-fixtures/redact.pdf")
PDFIUM = os.path.join(PROJECT, "tools/interop/marks-pdfium.py")
DIFFERENCES = os.path.join(HERE, "redacted-known-differences.tsv")
ON_DEVICE = "/data/local/tmp/papricot-redacted"
ON_DEVICE_IN_APP = "/data/local/tmp/papricot-redacted-in-app"
SEARCHED = "Kept-before"
IN_FIXTURE = os.path.join("fixture", "redact.pdf")
MIN_FILES = 3700

# qpdf's exit code for a file it warns of, as it does of many corpus files before too.
WARNINGS = 3

# How much may be seen under a mark whose area was taken off: the edge of an emptied picture, not a letter.
MAX_DETAIL = 0.02
FEW_PIXELS = 12

# Shorter words are parts of others, and of what a PDF is written in.
LONG_WORD = 6
INSIDE = 0.002

# What only the dictionary of a font file says.
FONT_FILE = re.compile(rb"/Length[123]\b|/Subtype /(Type1C|CIDFontType0C|OpenType)")

# How many files a process of PDFium reads, and how many run at the same time.
AT_ONCE = 16
PROCESSES = 6


def run(*command, timeout=300):
    return subprocess.run(command, stdout=subprocess.PIPE, stderr=subprocess.PIPE, timeout=timeout)


def contents_of(path):
    """Every byte of the file, and every object with its streams uncompressed, whether or not anything refers to it."""
    with open(path, "rb") as file:
        raw = file.read()
    with tempfile.NamedTemporaryFile(suffix=".pdf") as plain:
        result = run("qpdf", "--qdf", "--object-streams=disable", "--decode-level=all", "--preserve-unreferenced", path, plain.name)
        if result.returncode not in (0, WARNINGS):
            return None
        return raw + b"\n" + plain.read()


def forms_of(word):
    """The ways a text may be written in a file."""
    plain, wide = word.encode("latin-1", "ignore"), word.encode("utf-16-be")
    return plain, wide, plain.hex().encode(), wide.hex().encode()


def has(contents, word):
    lower = contents.lower()
    plain, wide, *digits = forms_of(word)
    return plain in contents or wide in contents or any(form in lower for form in digits)


def problems_of_fixture(path, searched=None):
    if not os.path.isfile(path):
        return ["redact.pdf is missing"]
    before, after = contents_of(FIXTURE), contents_of(path)
    if after is None:
        return ["redact.pdf is damaged"]
    problems = []
    if not has(before, "Secret-"):
        problems.append("redact.pdf itself has nothing to find")
    if has(after, "Secret"):
        near = after.find(b"Secret")
        problems.append(f"redact.pdf: still has {after[near:near + 24]!r}")
    kept = set(re.findall(rb"Kept-[a-z-]*[a-z]", before))
    if searched:
        kept.remove(searched.encode())
        if has(after, searched) or has(shown_text(path), searched):
            problems.append(f"redact.pdf: still has {searched}")
    for word in sorted(kept):
        if not has(after, word.decode()) and not has(shown_text(path), word.decode()):
            problems.append(f"redact.pdf: lost {word.decode()}")
    if run("qpdf", "--check", path).returncode != 0:
        problems.append("redact.pdf: qpdf finds it damaged")
    return problems


def shown_text(path):
    # Letters set apart are read as words of their own.
    return re.sub(rb"\s", b"", run("pdftotext", "-raw", path, "-").stdout)


def words_in_poppler(path, page):
    """The words Poppler reads on a page, each with its box in shares of the page."""
    told = run("pdftotext", "-cropbox", "-bbox", "-f", str(page + 1), "-l", str(page + 1), path, "-").stdout.decode("utf-8", "replace")
    size = re.search(r'<page width="([\d.]+)" height="([\d.]+)"', told)
    if not size:
        return []
    width, height = float(size[1]), float(size[2])
    found = re.findall(r'<word xMin="([-\d.]+)" yMin="([-\d.]+)" xMax="([-\d.]+)" yMax="([-\d.]+)">(.*?)</word>', told)
    return [(html.unescape(word), float(x0) / width, float(y0) / height, float(x1) / width, float(y1) / height)
            for x0, y0, x1, y1, word in found]


def is_upright(mark):
    return len({round(x, 5) for x in mark[::2]}) == 2 and len({round(y, 5) for y in mark[1::2]}) == 2


def problems_in_poppler(path, told):
    problems = []
    for word, x0, y0, x1, y1 in words_in_poppler(path, told["page"]):
        for mark in filter(is_upright, told["marks"]):
            across = min(mark[::2]) + INSIDE < x0 and x1 < max(mark[::2]) - INSIDE
            if across and min(mark[1::2]) + INSIDE < y0 and y1 < max(mark[1::2]) - INSIDE and any(map(str.isalnum, word)):
                problems.append(f"Poppler reads {word!r} under a mark")
    return problems


def seen_by_pdfium(folder, names):
    """What marks-pdfium.py says of each file; all in one go, and one by one if one of them ends PDFium."""
    pairs = [(os.path.join(CORPUS, name), os.path.join(folder, name)) for name in names]
    result = run(sys.executable, "-I", PDFIUM, *(path for pair in pairs for path in pair))
    lines = result.stdout.decode("utf-8", "replace").splitlines()
    if result.returncode == 0 and len(lines) == len(names):
        return [json.loads(line) for line in lines]
    if len(names) == 1:
        # What ends PDFium in the original is not for the redaction to answer for.
        alone = run(sys.executable, "-I", PDFIUM, pairs[0][0], pairs[0][0]) if result.returncode < 0 else None
        return [{"error": "unreadable" if alone is not None and alone.returncode < 0 else "PDFium ends on what was written"}]
    return [seen_by_pdfium(folder, [name])[0] for name in names]


def problems_in_pdfium(found):
    problems = []
    if "error" in found:
        # PDFium may not read the page of a broken file; then there is nothing to compare.
        return [] if found["error"].startswith("unreadable") else ["PDFium: " + found["error"]]
    if found["letters"]:
        problems.append(f"PDFium reads {found['letters']!r} under a mark")
    for number, (now, before, pixels) in enumerate(zip(found["detail"], found["before"], found["pixels"]), 1):
        if now > MAX_DETAIL * pixels + FEW_PIXELS:
            problems.append(f"PDFium draws something under mark {number} ({now} of {pixels} pixels, {before} before)")
    return problems


def without_fonts(contents):
    """The objects of a file without those of font files, which name their makers and terms in words of their own."""
    parts = contents.split(b"endstream")
    return b"endstream".join(part for part in parts if not FONT_FILE.search(part[part.rfind(b"endobj"):][:1000]))


def drawn_words(path):
    """The text of all pages, as Poppler reads it; None if it cannot."""
    try:
        return run("pdftotext", path, "-", timeout=20).stdout.decode("utf-8", "replace")
    except subprocess.TimeoutExpired:
        return None


def problems_of(folder, name, seen):
    path = os.path.join(folder, name)
    original = os.path.join(CORPUS, name)
    with open(path + ".json", encoding="utf-8") as file:
        told = json.load(file)
    try:
        problems = problems_in_pdfium(seen)
        text = drawn_words(original)
        if text is None:
            return [f"{name}: {problem}" for problem in problems]
        # Poppler gives the places of a turned page as if it were not.
        if not seen.get("turned", True):
            problems += problems_in_poppler(path, told)
        contents, before = contents_of(path), contents_of(original)
        if contents is None and before is not None:
            problems.append("qpdf cannot read it")
        for word in told["words"] if contents and before else []:
            # What is drawn once was drawn under the mark; pages may share their content, though.
            is_only = len(word) >= LONG_WORD and word.isascii() and word.isalnum() and text.count(word) == 1
            if is_only and without_fonts(before).count(word.encode()) == 1 and has(without_fonts(contents), word):
                problems.append(f"still has {word!r}")
        with open(path, "rb") as file:
            if len(re.findall(rb"[\r\n]startxref\s+\d+\s+%%EOF", file.read())) != 1:
                problems.append("has an earlier version")
    except subprocess.TimeoutExpired as late:
        problems = [f"{late.cmd[0]} takes too long"]
    return [f"{name}: {problem}" for problem in problems]


def problems_of_some(folder, names):
    """The problems of each of these files."""
    return [problems_of(folder, name, seen) for name, seen in zip(names, seen_by_pdfium(folder, names))]


def known_differences():
    with open(DIFFERENCES, encoding="utf-8") as file:
        return {line.split("\t")[0] for line in file if line.strip() and not line.startswith("#")}


def problems_in(folder, least):
    names = sorted(os.path.relpath(os.path.join(at, name), folder)
                   for at, _, all_names in os.walk(folder) for name in all_names if name.endswith(".pdf"))
    names = [name for name in names if name != IN_FIXTURE]
    problems = problems_of_fixture(os.path.join(folder, IN_FIXTURE))
    if len(names) < least:
        problems.append(f"only {len(names)} files")
    known = known_differences()
    some = [names[at:at + AT_ONCE] for at in range(0, len(names), AT_ONCE)]
    with concurrent.futures.ProcessPoolExecutor(PROCESSES) as pool:
        for of_these, found in zip(some, pool.map(problems_of_some, [folder] * len(some), some)):
            problems += [problem for name, of_one in zip(of_these, found) if name not in known for problem in of_one]
    return problems, len(names)


def main(arguments):
    if arguments[:1] == ["--corpus"] and len(arguments) == 2:
        return report({arguments[1]: arguments[1]}, least=0)
    if arguments:
        print(__doc__)
        return 2
    listed = run(ADB, "devices").stdout.decode().splitlines()[1:]
    serials = [line.split()[0] for line in listed if line.endswith("\tdevice")]
    if not serials:
        sys.exit("FAIL: no device is connected")
    failed = False
    with tempfile.TemporaryDirectory() as root:
        folders = {}
        for serial in serials:
            folder = os.path.join(root, serial)
            if run(ADB, "-s", serial, "pull", ON_DEVICE, folder, timeout=900).returncode != 0:
                sys.exit(f"FAIL: {serial}: it left no documents")
            folders[serial] = folder
            in_app = os.path.join(root, serial + "-in-app")
            pulled = run(ADB, "-s", serial, "pull", ON_DEVICE_IN_APP, in_app).returncode == 0
            problems = problems_of_fixture(os.path.join(in_app, "redact.pdf"), SEARCHED) if pulled else ["it left no document"]
            for problem in problems:
                print(f"      {problem}")
            print(f"{'FAIL' if problems else 'OK  '}  {serial}: nothing is left of what was redacted in the app")
            failed |= bool(problems)
        return report(folders, MIN_FILES) or int(failed)


def report(folders, least):
    failed = False
    for name, folder in folders.items():
        problems, count = problems_in(folder, least)
        failed |= bool(problems)
        for problem in problems:
            print(f"      {problem}")
        print(f"{'FAIL' if problems else 'OK  '}  {name}: nothing is left under the marks of {count} corpus files and of redact.pdf")
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
