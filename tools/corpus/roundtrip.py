#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 The Papricot Authors
# SPDX-License-Identifier: AGPL-3.0-or-later
"""Validates a PDF that was written from an original: the round-trip check from PLAN.md section 8.1.

A written file passes when:
  - qpdf finds it no worse than the original (clean stays clean; existing warnings may remain; never errors);
  - it has as many pages as the original;
  - every checked page renders the same as the original, both in Poppler (pdftoppm) and in Ghostscript, within a
    small per-pixel tolerance for anti-aliasing differences.
With --annotated, the written file is the original with one annotation added on page 1, as the app's save round trip
makes it (tools/corpus/check-saved.py): page 1 has one annotation more and every other checked page as many as before,
and pages are compared without their annotations.

Usage:
  roundtrip.py ORIGINAL WRITTEN               validate one pair; exit 1 on failure
  roundtrip.py --annotated ORIGINAL WRITTEN   validate a pair whose page 1 gained one annotation
  roundtrip.py --self-test                    rewrite sample corpus files with qpdf (must pass) and damage them (must fail)
"""

import json
import os
import re
import resource
import shutil
import subprocess
import sys
import tempfile

from PIL import Image, ImageChops, ImageStat

# Importing a sibling script must not leave a bytecode cache in the source tree.
sys.dont_write_bytecode = True
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from fetch import corpus_dir  # noqa: E402

DPI = 50
MAX_PAGES = 20
# The images compared are this script's own renders at DPI, not files from elsewhere: the largest page PDF allows
# (200 inches, a pixel more after rounding) gives 100 million pixels, more than PIL takes unwarned from any image.
Image.MAX_IMAGE_PIXELS = (201 * DPI) ** 2
# Mean absolute difference per pixel, in 8-bit gray levels, that still counts as the same rendering.
TOLERANCE = 2.0
TIMEOUT_SECONDS = 120


def limit_child():
    resource.setrlimit(resource.RLIMIT_AS, (2 << 30, 2 << 30))
    # Keeps crashes of the validators out of the system crash reporter (see expectations.py).
    resource.setrlimit(resource.RLIMIT_CORE, (1, 1))


def run(*args, stderr=subprocess.DEVNULL):
    return subprocess.run(args, stdout=subprocess.PIPE, stderr=stderr, text=True, errors="replace",
                          timeout=TIMEOUT_SECONDS, preexec_fn=limit_child)


def page_count(path):
    result = run("qpdf", "--show-npages", path)
    # Exit 3: qpdf read the file, with warnings.
    return int(result.stdout.strip()) if result.returncode in (0, 3) and result.stdout.strip().isdigit() else None


def messages(result, path):
    """What qpdf --check said in [result] about [path], without the file's name or where in it."""
    text = result.stdout.replace(path, "")
    return {re.sub(r"offset \d+", "offset", line) for line in text.splitlines()}


def qpdf_json(path, key, *objects):
    """The part [key] of qpdf's JSON for [path], limited to [objects] if given; None if qpdf cannot give it."""
    # qpdf names an object "number,generation" here, and "number generation R" in what it returns.
    selected = (f"--json-object={','.join(o.split()[:2])}" for o in objects)
    result = run("qpdf", "--json=2", f"--json-key={key}", *selected, path)
    try:
        return json.loads(result.stdout)[key]
    except (ValueError, KeyError):
        return None


def annotation_counts(path, pages):
    """
    How many annotations each of the first [pages] pages lists, or None if qpdf cannot tell. A page object the page tree
    uses more than once is listed once, so there may be fewer counts than pages.
    """
    listed = qpdf_json(path, "pages")
    if not listed:
        return None
    page_objects = [page["object"] for page in listed[:pages]]

    def values(*objects):
        found = qpdf_json(path, "qpdf", *objects)
        if not found or len(found) < 2:
            return None
        return {key[len("obj:"):]: value.get("value") for key, value in found[1].items()}

    pages_found = values(*page_objects)
    if pages_found is None:
        return None
    annots = [(pages_found.get(o) or {}).get("/Annots") for o in page_objects]
    # An array of annotations held in an object of its own.
    referenced = values(*{a for a in annots if isinstance(a, str)}) if any(isinstance(a, str) for a in annots) else {}
    if referenced is None:
        return None
    counts = []
    for a in annots:
        if isinstance(a, str):
            a = referenced.get(a)
        counts.append(len(a) if isinstance(a, list) else 0)
    return counts


def render(renderer, path, pages, out_dir, annotations=True):
    """
    Renders pages 1..pages to grayscale images, with or without their annotations; returns their paths in page order,
    those rendered before the renderer gave up or ran out of time.
    """
    os.makedirs(out_dir, exist_ok=True)
    try:
        render_with(renderer, path, pages, out_dir, annotations)
    except subprocess.TimeoutExpired:
        pass
    return sorted(os.path.join(out_dir, name) for name in os.listdir(out_dir))


def render_with(renderer, path, pages, out_dir, annotations):
    if renderer == "poppler":
        hide = [] if annotations else ["-hide-annotations"]
        run("pdftoppm", "-r", str(DPI), "-gray", *hide, "-f", "1", "-l", str(pages), path, os.path.join(out_dir, "p"))
    else:
        hide = [] if annotations else ["-dShowAnnots=false"]
        run("gs", "-q", "-dNOPAUSE", "-dBATCH", "-dSAFER", "-sDEVICE=pgmraw", f"-r{DPI}", *hide, "-dFirstPage=1",
            f"-dLastPage={pages}", f"-sOutputFile={os.path.join(out_dir, 'p-%04d.pgm')}", path)


def difference(image_a, image_b):
    with Image.open(image_a) as a, Image.open(image_b) as b:
        if a.size != b.size:
            return None
        return ImageStat.Stat(ImageChops.difference(a.convert("L"), b.convert("L"))).mean[0]


def validate(original, written, annotated=False):
    """Returns a list of problems; empty when the written file passes (with [annotated], see --annotated)."""
    # The written file may not be worse than the original: a clean original must stay clean, and qpdf warnings already
    # in the original may remain, but errors may never appear.
    # With --annotated, errors the original has may stay, as they do when a change is appended to its bytes, but no other.
    result_original = run("qpdf", "--check", original, stderr=subprocess.STDOUT)
    result_written = run("qpdf", "--check", written, stderr=subprocess.STDOUT)
    check_original, check_written = result_original.returncode, result_written.returncode
    kept_errors = annotated and check_original == 2 and check_written == 2 and \
        messages(result_written, written) <= messages(result_original, original)
    if (check_written not in (0, 3) and not kept_errors) or (check_original == 0 and check_written != 0):
        return [f"qpdf --check reports problems in the written file (exit {check_written}, original {check_original})"]
    pages_original, pages_written = page_count(original), page_count(written)
    # With --annotated, where qpdf cannot count the original's pages, there is nothing to compare them with.
    if pages_written != pages_original and not (annotated and pages_original is None):
        return [f"page count {pages_written}, original has {pages_original}"]
    pages = min(pages_original or 0, MAX_PAGES)
    if annotated:
        # Page 1 at least, even where qpdf cannot count the pages.
        counted = max(pages, 1)
        counts_original, counts_written = annotation_counts(original, counted), annotation_counts(written, counted)
        if counts_original and not counts_written:
            return ["qpdf cannot list the annotations of the written file"]
        if counts_original:
            expected = [counts_original[0] + 1] + counts_original[1:]
            if counts_written != expected:
                return [f"annotations per page {counts_written}, expected {expected}"]
        elif counts_written and counts_written[0] < 1:
            return ["page 1 of the written file has no annotation"]
    problems = []
    work = tempfile.mkdtemp(prefix="roundtrip-")
    try:
        for renderer in ("poppler", "ghostscript"):
            images_original = render(renderer, original, pages, os.path.join(work, renderer, "original"), not annotated)
            if len(images_original) != pages:
                continue  # the original itself does not render in this renderer; nothing to compare
            images_written = render(renderer, written, pages, os.path.join(work, renderer, "written"), not annotated)
            if len(images_written) != pages:
                problems.append(f"{renderer}: rendered {len(images_written)} of {pages} pages")
                continue
            for number, (a, b) in enumerate(zip(images_original, images_written), 1):
                diff = difference(a, b)
                if diff is None:
                    problems.append(f"{renderer}: page {number} has a different size")
                elif diff > TOLERANCE:
                    problems.append(f"{renderer}: page {number} differs (mean {diff:.1f} gray levels)")
    finally:
        shutil.rmtree(work)
    return problems


def self_test():
    """qpdf rewrites of valid corpus files must pass; damaged rewrites must fail."""
    root = corpus_dir()
    samples = sorted(os.path.join(root, "pdf20examples", n) for n in os.listdir(os.path.join(root, "pdf20examples")))
    # Single-page files plus multi-page ones, so that dropping the last page is exercised too.
    samples += [
        os.path.join(root, "pdfium", n)
        for n in ("hello_world.pdf", "rectangles.pdf", "text_font.pdf", "cropped_text.pdf", "unsupported_feature.pdf")
    ]
    samples = [s for s in samples if os.path.isfile(s) and page_count(s)]
    work = tempfile.mkdtemp(prefix="roundtrip-self-test-")
    failures = 0
    checked_damages = set()
    try:
        for sample in samples:
            name = os.path.basename(sample)
            rewritten = os.path.join(work, "rewritten.pdf")
            run("qpdf", "--object-streams=generate", "--compress-streams=y", sample, rewritten)
            problems = validate(sample, rewritten)
            if problems:
                failures += 1
                print(f"FAIL  {name}: a faithful rewrite was rejected: {problems}")
                continue
            annotated = add_note(rewritten, os.path.join(work, "annotated.pdf"))
            problems = validate(sample, annotated, annotated=True)
            if problems:
                failures += 1
                print(f"FAIL  {name}: a rewrite with one note added was rejected: {problems}")
                continue
            damaged = {
                "truncated": truncate(rewritten, os.path.join(work, "truncated.pdf")),
                "rotated page 1": qpdf_copy(rewritten, os.path.join(work, "rotated.pdf"), "--rotate=+90:1"),
            }
            annotated_damages = {
                "no note added": rewritten,
                "note added and page 1 rotated": qpdf_copy(annotated, os.path.join(work, "annotated-rotated.pdf"), "--rotate=+90:1"),
                "two notes added": add_note(annotated, os.path.join(work, "annotated-twice.pdf")),
            }
            if page_count(sample) > 1:
                damaged["last page dropped"] = qpdf_copy(
                    rewritten, os.path.join(work, "dropped.pdf"), "--pages", ".", f"1-{page_count(sample) - 1}", "--")
            for damage, path in damaged.items():
                checked_damages.add(damage)
                if not validate(sample, path):
                    failures += 1
                    print(f"FAIL  {name}: {damage} was accepted")
            for damage, path in annotated_damages.items():
                checked_damages.add(damage)
                if not validate(sample, path, annotated=True):
                    failures += 1
                    print(f"FAIL  {name}: {damage} was accepted as one note added")
        # An original's own errors may stay in a copy with one note added, but no new one may appear.
        error = "WARNING: x.pdf (object 3 0, offset 12): stream filter type is not name or array"

        def said(text):
            return subprocess.CompletedProcess([], 2, stdout=text)

        if not messages(said(error.replace("12", "99").replace("x.pdf", "y.pdf")), "y.pdf") <= messages(said(error), "x.pdf"):
            failures += 1
            print("FAIL  an error the original has, at another offset, was taken for a new one")
        if messages(said(error + "\nWARNING: y.pdf: new error"), "y.pdf") <= messages(said(error), "x.pdf"):
            failures += 1
            print("FAIL  a new error was taken for one the original has")
        expected_damages = {"truncated", "rotated page 1", "last page dropped", "no note added", "note added and page 1 rotated",
                            "two notes added"}
        if checked_damages != expected_damages:
            print(f"FAIL  self-test exercised only {sorted(checked_damages)}")
            return 1
        if failures:
            return 1
        print(f"OK    self-test: {len(samples)} faithful rewrites pass, with and without a note added; "
              "truncated, rotated and shortened copies fail, and so do copies with no note or two")
        return 0
    finally:
        shutil.rmtree(work)


def truncate(source, target):
    with open(source, "rb") as f:
        data = f.read()
    with open(target, "wb") as f:
        f.write(data[: len(data) * 2 // 3])
    return target


def add_note(source, target):
    """Writes [source] with a text annotation added to page 1, through qpdf's JSON update; returns [target]."""
    page = qpdf_json(source, "pages")[0]["object"]
    header, objects = qpdf_json(source, "qpdf", page)
    note = f"{header['maxobjectid'] + 1} 0 R"
    value = dict(objects[f"obj:{page}"]["value"])
    update = {f"obj:{note}": {"value": {"/Type": "/Annot", "/Subtype": "/Text", "/Rect": [10, 10, 30, 30], "/Contents": "u:Note"}}}
    annots = value.get("/Annots")
    if isinstance(annots, str):
        listed = qpdf_json(source, "qpdf", annots)[1][f"obj:{annots}"]["value"]
        update[f"obj:{annots}"] = {"value": listed + [note]}
    else:
        value["/Annots"] = (annots or []) + [note]
        update[f"obj:{page}"] = {"value": value}
    update_file = target + ".json"
    with open(update_file, "w") as f:
        json.dump({"qpdf": [header, update]}, f)
    run("qpdf", source, f"--update-from-json={update_file}", target)
    os.remove(update_file)
    return target


def qpdf_copy(source, target, *options):
    run("qpdf", source, *options, target)
    return target


def main(args):
    if args == ["--self-test"]:
        return self_test()
    annotated = args[:1] == ["--annotated"]
    if annotated:
        args = args[1:]
    if len(args) != 2:
        print(__doc__)
        return 2
    problems = validate(*args, annotated=annotated)
    if problems:
        for problem in problems:
            print(f"FAIL  {problem}")
        return 1
    print(f"OK    {args[1]} is a faithful copy of {args[0]}")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
