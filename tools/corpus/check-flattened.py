#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 The Papricot Authors
# SPDX-License-Identifier: AGPL-3.0-or-later
"""Checks the forms CorpusFlattenFormsTest flattened on each connected device (docs/adr/0054-reset-flatten-xfa.md).

The test fills in every form of the corpus, saves it, flattens it and saves it again, both in
/data/local/tmp/papricot-flattened under its path in the corpus: NAME.pdf filled in and NAME-flattened.pdf. This script
pulls them and checks each flattened form: qpdf finds it no worse than the filled one, and Poppler, Ghostscript, PDFium
and pdf.js each draw its pages as they draw the filled one's.
Readers draw live fields in ways of their own (Ghostscript leaves out those not meant for print, PDFium draws their borders
lighter), so for the filled form they are given a copy whose fields are plain annotations with the same drawings. Fields the
file has no drawing for, or asks every reader to draw anew (/NeedAppearances), are drawn by the app when it flattens them:
they are left out here, at the places the test wrote to NAME.json, and the test itself compares them on the device.

Usage: check-flattened.py   (devices from `adb devices`; run after the device tests)
"""

import base64
import collections
import concurrent.futures
import json
import os
import re
import shutil
import subprocess
import sys
import tempfile
import zlib

# Importing a sibling script must not leave a bytecode cache in the source tree.
sys.dont_write_bytecode = True
HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
from PIL import Image, ImageChops, ImageFilter  # noqa: E402
from roundtrip import FILLED_MARGIN, RENDERERS, no_worse, render, run  # noqa: E402

ROOT = os.path.dirname(os.path.dirname(HERE))
ADB = os.path.join(os.environ.get("ANDROID_HOME") or os.path.expanduser("~/Android/Sdk"), "platform-tools", "adb")
ON_DEVICE = "/data/local/tmp/papricot-flattened"
PULLED = os.path.join(ROOT, "build", "corpus-flattened")
FLATTENED = "-flattened.pdf"
MIN_FORMS = 130
DPI = 72
# A pixel differs where nothing within a pixel of it is as dark, or as light, within this many gray levels: lines and
# letters drawn from the page and from a field fall on slightly different places of the pixel grid.
CHANGED = 64
# How many pixels of a page may differ: far fewer than one short word has.
MAX_DIFFERING = 10
# The annotation flags that keep a field off the screen (invisible, hidden, no view), and the one that has it printed.
HIDDEN = 2
NOT_SHOWN = 1 | HIDDEN | 32
PRINTED = 4
# How qpdf's JSON refers to an object.
REFERENCE = re.compile(r"\d+ \d+ R")
# The identifier of a saved file, the second, written in hexadecimal or as text.
SAVED_ID = re.compile(rb"/ID\s*\[\s*<[0-9A-Fa-f]*>\s*(?:<[0-9A-Fa-f]*>|\((?:\\.|[^\\)])*\))\s*\]", re.DOTALL)
# A form whose flattened copy without one of its texts every reader must find different.
SELF_TEST_FORM = "forms/irs-w9-2024"
# Differences of a reader's own: each form, why, and in which readers. One that no longer occurs fails the check.
EXPLAINED = {
    # Its fields do not turn with their turned pages (the flag "no rotate"), which these two do not follow for annotations.
    "qpdf/qpdf/manual-appearances": {"ghostscript", "pdfjs"},
}


def devices():
    out = subprocess.run([ADB, "devices"], stdout=subprocess.PIPE, text=True, check=True).stdout
    return [line.split()[0] for line in out.splitlines()[1:] if line.strip().endswith("\tdevice")]


def pull(serial):
    """Pulls the device's flattened forms; returns the folder they are in, or None if the device has none."""
    target = os.path.join(PULLED, serial)
    shutil.rmtree(target, ignore_errors=True)
    os.makedirs(os.path.dirname(target), exist_ok=True)
    result = subprocess.run([ADB, "-s", serial, "pull", ON_DEVICE, target], stdout=subprocess.DEVNULL,
                            stderr=subprocess.PIPE, text=True)
    return target if result.returncode == 0 and os.path.isdir(target) else None


def flattened_forms(folder):
    """The path in the corpus of each form in [folder]."""
    return sorted(os.path.relpath(os.path.join(directory, name), folder)[:-len(FLATTENED)]
                  for directory, _, names in os.walk(folder) for name in names if name.endswith(FLATTENED))


def outside(a, b):
    """The pixels of [a] outside the range of the pixels of [b] around them, as an image that is white there."""
    lightest, darkest = b.filter(ImageFilter.MaxFilter(3)), b.filter(ImageFilter.MinFilter(3))
    return ImageChops.lighter(ImageChops.subtract(a, lightest), ImageChops.subtract(darkest, a))


def count_differing(a, b):
    """How many pixels of two gray images of one size differ."""
    return sum(ImageChops.lighter(outside(a, b), outside(b, a)).histogram()[CHANGED:])


def gray(path):
    with Image.open(path) as image:
        return image.convert("L")


def read_objects(path):
    """[path] as qpdf writes a whole PDF in JSON: its header and its objects, with the data of its streams in base64."""
    return json.loads(run("qpdf", "--json-output", "--decode-level=none", path).stdout)["qpdf"]


def write_objects(header, objects, target):
    """
    Writes the PDF [header] and [objects] make to [target]. Changing only some objects with qpdf's --update-from-json
    leaves some of them as they were, where a file keeps several in one stream (qpdf 12.3).
    """
    source = target + ".json"
    with open(source, "w", encoding="utf-8") as out:
        json.dump({"qpdf": [header, objects]}, out)
    run("qpdf", "--json-input", source, target)
    os.remove(source)


def fields_as_annotations(filled, target):
    """
    Writes [filled] to [target] with the fields flattening draws into the page as plain annotations (stamps) with the same
    drawings, for readers to draw as they draw any; returns the object numbers of those that have a drawing to compare.
    """
    header, objects = read_objects(filled)
    values = {key[len("obj:"):]: entry["value"] for key, entry in objects.items() if "value" in entry}

    def found(value):
        return values.get(value) if isinstance(value, str) and REFERENCE.fullmatch(value) else value

    def inherited(widget, key):
        for _ in range(32):
            if key in widget:
                return found(widget[key])
            widget = found(widget.get("/Parent"))
            if not isinstance(widget, dict):
                return None
        return None

    def has_drawing(widget):
        normal = (found(widget.get("/AP")) or {}).get("/N")
        states = found(normal)
        chosen = states.get(widget.get("/AS")) if isinstance(states, dict) else normal
        return isinstance(chosen, str) and "stream" in objects.get("obj:" + chosen, {})

    root = objects["trailer"]["value"]["/Root"]
    form = found(values[root].get("/AcroForm")) or {}
    changed, compared, signed = {}, set(), False
    for name, widget in values.items():
        if not isinstance(widget, dict) or found(widget.get("/Subtype")) != "/Widget":
            continue
        kind, flags = inherited(widget, "/FT"), found(widget.get("/F")) or 0
        signed = signed or kind == "/Sig"
        if kind is None or inherited(widget, "/T") is None:
            # The app does not show these, which are no fields, and flattening removes them.
            changed[name] = {**widget, "/F": flags | HIDDEN}
            continue
        if kind == "/Sig" or flags & NOT_SHOWN or "/OC" in widget:
            continue
        kept = {key: value for key, value in widget.items() if key not in ("/FT", "/T", "/V", "/Parent", "/Kids", "/AA", "/A")}
        changed[name] = {**kept, "/Subtype": "/Stamp", "/F": flags | PRINTED}
        if has_drawing(widget) and form.get("/NeedAppearances") is not True:
            compared.add(int(name.split()[0]))
    if not signed:
        changed[root] = {key: value for key, value in values[root].items() if key != "/AcroForm"}
    objects.update({"obj:" + name: {"value": value} for name, value in changed.items()})
    write_objects(header, objects, target)
    return compared


def page_problem(before, after, page, compared):
    """
    What is wrong with [after], a renderer's gray image of a flattened page, or None: it must be as [before], but for the
    fields of [page], as the test describes it, that are not [compared].
    """
    if before.size != after.size:
        return f"is {after.size}, was {before.size}"
    scale = before.width / page["width"]
    for field in page["fields"]:
        if field["object"] not in compared:
            left, top, right, bottom = (int(edge * scale) for edge in field["area"])
            box = (left - FILLED_MARGIN, top - FILLED_MARGIN, right + 1 + FILLED_MARGIN, bottom + 1 + FILLED_MARGIN)
            before.paste(255, box)
            after.paste(255, box)
    count = count_differing(before, after)
    return f"differs in {count} pixels" if count > MAX_DIFFERING else None


def problems_of(filled, flattened):
    """Each problem of [flattened], as (renderer or qpdf, what)."""
    worse, _ = no_worse(filled, flattened)
    if worse:
        return [("qpdf", problem) for problem in worse]
    with open(filled[:-len(".pdf")] + ".json", encoding="utf-8") as described:
        described = json.load(described)
    pages = max(page["page"] for page in described)
    work = tempfile.mkdtemp(prefix="flattened-")
    try:
        plain = os.path.join(work, "plain.pdf")
        compared = fields_as_annotations(filled, plain)
        with concurrent.futures.ThreadPoolExecutor(max_workers=len(RENDERERS)) as pool:
            found = pool.map(lambda renderer: renderer_problem(renderer, plain, flattened, work, described, pages, compared), RENDERERS)
            return [(renderer, problem) for renderer, problem in zip(RENDERERS, found) if problem]
    finally:
        shutil.rmtree(work)


def renderer_problem(renderer, plain, flattened, work, described, pages, compared):
    """What is wrong with how [renderer] draws [flattened], or None."""
    before = render(renderer, plain, pages, os.path.join(work, renderer, "filled"), dpi=DPI)
    after = render(renderer, flattened, pages, os.path.join(work, renderer, "flattened"), dpi=DPI)
    if len(after) < len(before):
        return f"rendered {len(after)} of {len(before)} pages"
    problems = []
    for page in described[:len(before)]:
        number = page["page"]
        if number <= len(before):
            problem = page_problem(gray(before[number - 1]), gray(after[number - 1]), page, compared)
            if problem:
                problems.append(f"page {number} {problem}")
    return ", ".join(problems) or None


def content_of(stream):
    """The data of [stream], decompressed if it is."""
    data = base64.b64decode(stream["data"])
    return zlib.decompress(data) if stream["dict"].get("/Filter") in ("/FlateDecode", ["/FlateDecode"]) else data


def without_a_text(flattened, target):
    """Writes [flattened] to [target] without the drawing of one of its fields that shows the text filled in."""
    header, objects = read_objects(flattened)
    found = [entry["value"] for entry in objects.values() if isinstance(entry.get("value"), dict)]
    # The page's own resources, or its list of drawings, may each be an object of its own.
    found += [value["/Resources"] for value in found if isinstance(value.get("/Resources"), dict)]
    found += [value["/XObject"] for value in found if isinstance(value.get("/XObject"), dict)]
    drawings = {value for listed in found for name, value in listed.items() if name.startswith("/Flattened")}
    drawing = next(name for name in sorted(drawings) if b"(Text " in content_of(objects["obj:" + name]["stream"]))
    objects["obj:" + drawing]["stream"].update({"dict": {**objects["obj:" + drawing]["stream"]["dict"], "/Filter": []}, "data": ""})
    write_objects(header, objects, target)
    return target


def self_test(folder):
    """Returns the readers in which a flattened form that lost a text passes."""
    filled = os.path.join(folder, SELF_TEST_FORM + ".pdf")
    work = tempfile.mkdtemp(prefix="flattened-self-test-")
    try:
        damaged = without_a_text(filled[:-len(".pdf")] + FLATTENED, os.path.join(work, "damaged.pdf"))
        found = {renderer for renderer, problem in problems_of(filled, damaged) if " differs in " in problem}
        return [renderer for renderer in RENDERERS if renderer not in found]
    finally:
        shutil.rmtree(work)


def main():
    serials = devices()
    if not serials:
        print("No device or emulator connected.", file=sys.stderr)
        return 1
    # Devices mostly write the same files, which are checked once: the form and its two files, to the devices they are from.
    jobs = collections.OrderedDict()
    for serial in serials:
        folder = pull(serial)
        forms = flattened_forms(folder) if folder else []
        if len(forms) < MIN_FORMS:
            print(f"FAIL  {serial} has {len(forms)} flattened forms, expected at least {MIN_FORMS}; "
                  "CorpusFlattenFormsTest must run first")
            return 1
        for form in forms:
            pair = [os.path.join(folder, form + end) for end in (".pdf", FLATTENED)]
            same = next((job for job in jobs if job[0] == form and all(map(same_file, pair, job[1]))), None)
            jobs.setdefault(same or (form, tuple(pair)), []).append(serial)
    failed = False
    for renderer in self_test(os.path.join(PULLED, serials[0])):
        failed = True
        print(f"FAIL  self-test: {renderer} was not found to miss a field's text")
    with concurrent.futures.ThreadPoolExecutor(max_workers=max(1, (os.cpu_count() or 2) // 3)) as pool:
        for ((form, _), from_devices), problems in zip(jobs.items(), pool.map(lambda job: problems_of(*job[1]), jobs)):
            explained = EXPLAINED.get(form, set())
            for renderer in sorted(explained - {renderer for renderer, _ in problems}):
                failed = True
                print(f"FAIL  {'+'.join(from_devices)} {form}: {renderer} draws it alike now: take it out of EXPLAINED")
            for renderer, problem in problems:
                if renderer in explained:
                    continue
                failed = True
                print(f"FAIL  {'+'.join(from_devices)} {form}: {renderer}: {problem}")
    if not failed:
        print(f"OK    {len(jobs)} flattened forms are drawn as they were filled in")
    return 1 if failed else 0


def same_file(a, b):
    """Whether two files are the same but for the identifier each gets when it is saved."""
    with open(a, "rb") as file_a, open(b, "rb") as file_b:
        return SAVED_ID.sub(b"", file_a.read()) == SAVED_ID.sub(b"", file_b.read())


if __name__ == "__main__":
    sys.exit(main())
