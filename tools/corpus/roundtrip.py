#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 The Papricot Authors
# SPDX-License-Identifier: AGPL-3.0-or-later
"""Validates a PDF that was written from an original: the round-trip check from PLAN.md section 8.1.

A written file passes when:
  - qpdf finds it no worse than the original (clean stays clean; existing warnings may remain; never errors);
  - it has as many pages as the original;
  - every checked page renders the same as the original, both in Poppler (pdftoppm) and in Ghostscript, within a
    small per-pixel tolerance for anti-aliasing differences.

Usage:
  roundtrip.py ORIGINAL WRITTEN   validate one pair; exit 1 on failure
  roundtrip.py --self-test        rewrite sample corpus files with qpdf (must pass) and damage them (must fail)
"""

import os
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
# Mean absolute difference per pixel, in 8-bit gray levels, that still counts as the same rendering.
TOLERANCE = 2.0
TIMEOUT_SECONDS = 120


def limit_child():
    resource.setrlimit(resource.RLIMIT_AS, (2 << 30, 2 << 30))
    # Keeps crashes of the validators out of the system crash reporter (see expectations.py).
    resource.setrlimit(resource.RLIMIT_CORE, (1, 1))


def run(*args):
    return subprocess.run(args, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, text=True, errors="replace",
                          timeout=TIMEOUT_SECONDS, preexec_fn=limit_child)


def page_count(path):
    result = run("qpdf", "--show-npages", path)
    return int(result.stdout.strip()) if result.returncode == 0 and result.stdout.strip().isdigit() else None


def render(renderer, path, pages, out_dir):
    """Renders pages 1..pages to grayscale images; returns their paths in page order."""
    os.makedirs(out_dir, exist_ok=True)
    if renderer == "poppler":
        run("pdftoppm", "-r", str(DPI), "-gray", "-f", "1", "-l", str(pages), path, os.path.join(out_dir, "p"))
    else:
        run("gs", "-q", "-dNOPAUSE", "-dBATCH", "-dSAFER", "-sDEVICE=pgmraw", f"-r{DPI}", "-dFirstPage=1",
            f"-dLastPage={pages}", f"-sOutputFile={os.path.join(out_dir, 'p-%04d.pgm')}", path)
    return sorted(os.path.join(out_dir, name) for name in os.listdir(out_dir))


def difference(image_a, image_b):
    with Image.open(image_a) as a, Image.open(image_b) as b:
        if a.size != b.size:
            return None
        return ImageStat.Stat(ImageChops.difference(a.convert("L"), b.convert("L"))).mean[0]


def validate(original, written):
    """Returns a list of problems; empty when the written file passes."""
    # The written file may not be worse than the original: a clean original must stay clean, and qpdf warnings already
    # in the original may remain, but errors may never appear.
    check_original, check_written = run("qpdf", "--check", original).returncode, run("qpdf", "--check", written).returncode
    if check_written not in (0, 3) or (check_original == 0 and check_written != 0):
        return [f"qpdf --check reports problems in the written file (exit {check_written}, original {check_original})"]
    pages_original, pages_written = page_count(original), page_count(written)
    if pages_written != pages_original:
        return [f"page count {pages_written}, original has {pages_original}"]
    pages = min(pages_original or 0, MAX_PAGES)
    problems = []
    work = tempfile.mkdtemp(prefix="roundtrip-")
    try:
        for renderer in ("poppler", "ghostscript"):
            images_original = render(renderer, original, pages, os.path.join(work, renderer, "original"))
            images_written = render(renderer, written, pages, os.path.join(work, renderer, "written"))
            if len(images_original) != pages:
                continue  # the original itself does not render in this renderer; nothing to compare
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
            damaged = {
                "truncated": truncate(rewritten, os.path.join(work, "truncated.pdf")),
                "rotated page 1": qpdf_copy(rewritten, os.path.join(work, "rotated.pdf"), "--rotate=+90:1"),
            }
            if page_count(sample) > 1:
                damaged["last page dropped"] = qpdf_copy(
                    rewritten, os.path.join(work, "dropped.pdf"), "--pages", ".", f"1-{page_count(sample) - 1}", "--")
            for damage, path in damaged.items():
                checked_damages.add(damage)
                if not validate(sample, path):
                    failures += 1
                    print(f"FAIL  {name}: {damage} was accepted")
        if checked_damages != {"truncated", "rotated page 1", "last page dropped"}:
            print(f"FAIL  self-test exercised only {sorted(checked_damages)}")
            return 1
        if failures:
            return 1
        print(f"OK    self-test: {len(samples)} faithful rewrites pass; truncated, rotated and shortened copies fail")
        return 0
    finally:
        shutil.rmtree(work)


def truncate(source, target):
    with open(source, "rb") as f:
        data = f.read()
    with open(target, "wb") as f:
        f.write(data[: len(data) * 2 // 3])
    return target


def qpdf_copy(source, target, *options):
    run("qpdf", source, *options, target)
    return target


def main(args):
    if args == ["--self-test"]:
        return self_test()
    if len(args) != 2:
        print(__doc__)
        return 2
    problems = validate(*args)
    if problems:
        for problem in problems:
            print(f"FAIL  {problem}")
        return 1
    print(f"OK    {args[1]} is a faithful copy of {args[0]}")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
