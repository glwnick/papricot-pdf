#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 The Papricot Authors
# SPDX-License-Identifier: AGPL-3.0-or-later
"""Validates a PDF that was written from an original: the round-trip check from PLAN.md section 8.1.

A written file passes when:
  - qpdf finds it no worse than the original (clean stays clean; existing warnings may remain; never errors);
  - it has as many pages as the original;
  - every checked page renders the same as the original in Poppler (pdftoppm), Ghostscript, PDFium (as Chrome shows
    it) and pdf.js (as Firefox shows it), within a small per-pixel tolerance for anti-aliasing differences.
PDFium and pdf.js come from tools/interop/fetch.py.
With --annotated, the written file is the original with one annotation added on page 1, as the app's save round trip
makes it (tools/corpus/check-saved.py): page 1 has one annotation more and every other checked page as many as before,
and pages are compared without their annotations.
With --filled, the written file is the original with text fields filled in (tools/corpus/check-filled.py): it holds the
values given, every other text field keeps its own, PDFium (Chrome) and pdf.js (Firefox) read the same values, and every
renderer draws the checked pages as before outside the filled widgets and, inside them, something new that PDFium draws
too (Poppler and Ghostscript have no way to read fields here, so they are checked by what they draw).
With --signed, the written file is the original with one signature that shows (tools/interop/check-signed.py): every
renderer draws the checked pages as before but for one box on the signature's page, no larger than its field, and that box
is where PDFium draws it.

Usage:
  roundtrip.py ORIGINAL WRITTEN               validate one pair; exit 1 on failure
  roundtrip.py --annotated ORIGINAL WRITTEN   validate a pair whose page 1 gained one annotation
  roundtrip.py --filled ORIGINAL WRITTEN VALUES.json
                                              validate a pair whose text fields VALUES names (full name to value) were filled
  roundtrip.py --signed ORIGINAL WRITTEN      validate a pair where one signature was added
  roundtrip.py --self-test                    rewrite sample corpus files with qpdf (must pass) and damage them (must fail),
                                              in every renderer on its own too
"""

import base64
import json
import os
import re
import resource
import shutil
import subprocess
import sys
import tempfile

from PIL import Image, ImageChops, ImageDraw, ImageFilter, ImageStat

# Importing a sibling script must not leave a bytecode cache in the source tree.
sys.dont_write_bytecode = True
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from fetch import corpus_dir  # noqa: E402

# Poppler and Ghostscript, then PDFium and pdf.js from tools/interop, which fetch.py there installs.
RENDERERS = ("poppler", "ghostscript", "pdfium", "pdfjs")
INTEROP = os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))), "interop")

DPI = 50
MAX_PAGES = 20
# The images compared are this script's own renders at DPI, not files from elsewhere: the largest page PDF allows
# (200 inches, a pixel more after rounding) gives 100 million pixels, more than PIL takes unwarned from any image.
Image.MAX_IMAGE_PIXELS = (201 * DPI) ** 2
# Mean absolute difference per pixel, in 8-bit gray levels, that still counts as the same rendering.
TOLERANCE = 2.0
# Filled forms are drawn finer, for their small text; a filled widget's drawing may reach this many pixels past its
# rectangle (its border's anti-aliasing), and each renderer's drawing in it must lie within REACH pixels of PDFium's for
# MIN_SHARED of it, where a pixel is drawn this far from white (as tools/interop/check-interop.py compares drawings).
FILLED_DPI = 100
FILLED_MARGIN = 2
REACH = 2
MIN_SHARED = 0.95
DRAWN = 48
# A light gray line that falls between two pixels is spread over both, each half as far from white: where a form's own
# lines are looked for again, this much counts.
FAINT = DRAWN // 2
# A signature's drawing may end this many pixels from where PDFium's does, and is looked for on this many pages at most.
SIGNED_REACH = 4
MAX_SIGNED_PAGES = 60
TIMEOUT_SECONDS = 120
# Address space a validator may use.
MEMORY_LIMIT_BYTES = 2 << 30
# Writable memory Node may map (see limit_node): its threads and allocators map far more than they touch, and at 2 GB
# pdf.js dropped the 5000 by 5000 image of pdfium/bug_1646.pdf now and then (580 MB resident), so a check flaked.
NODE_MEMORY_LIMIT_BYTES = 4 << 30
# Node's JavaScript heap, inside NODE_MEMORY_LIMIT_BYTES with room for image and canvas buffers, which it does not count.
NODE_HEAP_MB = 1536
# A page with a large green box, laid over a page to plant a difference.
OVERLAY = os.path.join(os.path.dirname(os.path.dirname(INTEROP)), "core", "testing", "src", "main", "assets", "papricot-fixtures",
                       "smoke.pdf")


def pdfjs_project():
    """Where tools/interop/fetch.py installed pdf.js."""
    return os.path.join(os.environ.get("PAPRICOT_INTEROP") or os.path.expanduser("~/papricot-interop"), "pdfjs")


def limit_child():
    """Keeps crashes of the validators out of the system crash reporter (see expectations.py), and their memory bounded."""
    resource.setrlimit(resource.RLIMIT_CORE, (1, 1))
    resource.setrlimit(resource.RLIMIT_AS, (MEMORY_LIMIT_BYTES, MEMORY_LIMIT_BYTES))


def limit_node():
    """
    As limit_child for Node, whose engine reserves far more address space than it uses: its writable memory is limited
    instead (RLIMIT_DATA), which counts what its heap option does not, the buffers of decoded images and of the canvas.
    """
    resource.setrlimit(resource.RLIMIT_CORE, (1, 1))
    resource.setrlimit(resource.RLIMIT_DATA, (NODE_MEMORY_LIMIT_BYTES, NODE_MEMORY_LIMIT_BYTES))


def run(*args, stderr=subprocess.DEVNULL, limit=limit_child, text_in=None):
    return subprocess.run(args, input=text_in, stdout=subprocess.PIPE, stderr=stderr, text=True, errors="replace",
                          timeout=TIMEOUT_SECONDS, preexec_fn=limit)


def page_count(path):
    result = run("qpdf", "--show-npages", path)
    # Exit 3: qpdf read the file, with warnings.
    return int(result.stdout.strip()) if result.returncode in (0, 3) and result.stdout.strip().isdigit() else None


def messages(result, path, moved=False):
    """
    What qpdf --check said in [result] about [path], without the file's name or where in it; with [moved] pages, also without
    the numbers of pages and objects, as the same fault then has others, and the version, as a new file has its own.
    """
    text = result.stdout.replace(path, "")
    lines = {re.sub(r"offset \d+", "offset", line) for line in text.splitlines()}
    if not moved:
        return lines
    return {re.sub(r"\b(page|object) \d+( 0)?", r"\1", line) for line in lines if not line.startswith("PDF Version: ")}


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


def objects_of(path, ids, stream_data=False):
    """
    The objects [ids] ("12 0 R") of [path] as qpdf gives their values, streams as {"stream": {"dict", "data"}}, with their
    data decoded as far as qpdf can and in base64 if [stream_data]; None if qpdf cannot give them.
    """
    if not ids:
        return {}
    data = ["--json-stream-data=inline", "--decode-level=generalized"] if stream_data else []
    selected = (f"--json-object={','.join(i.split()[:2])}" for i in ids)
    result = run("qpdf", "--json=2", "--json-key=qpdf", *selected, *data, path)
    try:
        found = json.loads(result.stdout)["qpdf"][1]
    except (ValueError, KeyError, IndexError):
        return None
    return {key[len("obj:"):]: value for key, value in found.items() if key.startswith("obj:")}


REFERENCE = re.compile(r"^\d+ \d+ R$")
# Keys that point back up, to the page or to other annotations, which are compared on their own.
NOT_FOLLOWED = {"/P", "/Parent", "/Popup", "/IRT"}
# More objects than this under a page's annotations are too many to compare, which fails the check.
MAX_ANNOTATION_OBJECTS = 3000
# What annotations_by_page gives for a file whose annotations reach more objects than that.
TOO_MANY = "too many"


def annotations_by_page(path, pages):
    """
    Every annotation of the first [pages] pages of [path], each as one text of everything it holds, the objects it refers
    to put in place of the references (so object numbers, which a full save changes, do not count), streams with their
    decoded data, and numbers to four decimals; None if qpdf cannot give them, TOO_MANY if they reach too many objects.
    Pages are never followed, as a link's destination or an action may name one: a reference to a page stands for any.
    """
    listed = qpdf_json(path, "pages")
    if not listed:
        return None
    every_page = {page["object"] for page in listed}
    page_ids = [page["object"] for page in listed[:pages]]
    known = objects_of(path, page_ids)
    if known is None:
        return None
    annots = [(known.get(p) or {}).get("value", {}).get("/Annots") for p in page_ids]
    # Every object the annotations reach, level by level, one qpdf call per level.
    # An annotation may also be written in the page's array itself, not as an object of its own.
    wanted = sorted({r for a in annots for r in references(a)} - every_page)
    while wanted:
        if len(known) + len(wanted) > MAX_ANNOTATION_OBJECTS:
            return TOO_MANY
        found = objects_of(path, wanted)
        if found is None:
            return None
        known.update(found)
        wanted = sorted({r for v in found.values() for r in references(v) if r not in known} - every_page)
    streams = [i for i, v in known.items() if "stream" in v and i not in page_ids]
    with_data = objects_of(path, streams, stream_data=True)
    if with_data is None:
        return None
    known.update(with_data)

    def canonical(value, seen):
        if isinstance(value, str) and REFERENCE.match(value):
            target = known.get(value)
            if target is None or value in seen or value in every_page:
                return "<reference>"
            inner = target.get("stream", target.get("value"))
            return canonical(inner, seen | {value})
        if isinstance(value, dict):
            return {k: "<reference>" if k in NOT_FOLLOWED else canonical(v, seen) for k, v in value.items()}
        if isinstance(value, list):
            return [canonical(v, seen) for v in value]
        if isinstance(value, (int, float)) and not isinstance(value, bool):
            # 1.0 and 1 are the same number, which a writer may write either way.
            number = round(float(value), 4)
            return int(number) if number.is_integer() else number
        return value

    result = []
    for a in annots:
        if isinstance(a, str) and REFERENCE.match(a):
            a = (known.get(a) or {}).get("value")
        result.append([json.dumps(canonical(r, frozenset()), sort_keys=True) for r in a] if isinstance(a, list) else [])
    return result


def references(value):
    """The objects [value] refers to, not following NOT_FOLLOWED keys."""
    if isinstance(value, str):
        return [value] if REFERENCE.match(value) else []
    if isinstance(value, dict):
        return [r for k, v in value.items() if k not in NOT_FOLLOWED for r in references(v)]
    if isinstance(value, list):
        return [r for v in value for r in references(v)]
    return []


def changed_annotations(original, written, pages):
    """
    How the annotations of [original] fare in [written], which has one annotation more on page 1: a problem if one is gone
    or changed in any way; None if they are all kept (or qpdf cannot compare them).
    """
    before, after = annotations_by_page(original, pages), annotations_by_page(written, pages)
    if TOO_MANY in (before, after):
        return f"the annotations reach more than {MAX_ANNOTATION_OBJECTS} objects, too many to compare"
    if before is None or after is None:
        return None
    for number, (kept, now) in enumerate(zip(before, after), 1):
        remaining = list(now)
        for annotation in kept:
            if annotation not in remaining:
                return f"page {number}: an annotation of the original is changed or gone: {annotation[:300]}"
            remaining.remove(annotation)
    return None


def render(renderer, path, pages, out_dir, annotations=True, color=False, dpi=DPI, forms=False):
    """
    Renders pages 1..pages to grayscale images (or in [color]), with or without their annotations, and with [forms], their
    form fields as a form being filled in (PDFium through its form filling, as Chrome; pdf.js from their appearance
    streams, as Firefox prints them); returns their paths in page order, those rendered before the renderer gave up or
    ran out of time.
    """
    os.makedirs(out_dir, exist_ok=True)
    try:
        render_with(renderer, path, pages, out_dir, "forms" if forms else annotations, color, dpi)
    except subprocess.TimeoutExpired:
        pass
    return sorted(os.path.join(out_dir, name) for name in os.listdir(out_dir))


def render_with(renderer, path, pages, out_dir, annotations, color, dpi):
    mode = "color" if color else "gray"
    shown = annotations if annotations == "forms" else "annotations" if annotations else "plain"
    if renderer == "poppler":
        hide = [] if annotations else ["-hide-annotations"]
        gray = [] if color else ["-gray"]
        run("pdftoppm", "-r", str(dpi), *gray, *hide, "-f", "1", "-l", str(pages), path, os.path.join(out_dir, "p"))
    elif renderer == "ghostscript":
        hide = [] if annotations else ["-dShowAnnots=false"]
        device = "ppmraw" if color else "pgmraw"
        run("gs", "-q", "-dNOPAUSE", "-dBATCH", "-dSAFER", f"-sDEVICE={device}", f"-r{dpi}", *hide, "-dFirstPage=1",
            f"-dLastPage={pages}", f"-sOutputFile={os.path.join(out_dir, 'p-%04d.' + device[:3])}", path)
    elif renderer == "pdfium":
        run(sys.executable, "-I", os.path.join(INTEROP, "render-pdfium.py"), path, str(pages), str(dpi), out_dir, mode, shown)
    else:
        run("node", f"--max-old-space-size={NODE_HEAP_MB}", os.path.join(INTEROP, "render-pdfjs.mjs"), pdfjs_project(), path,
            str(pages), str(dpi), out_dir, mode, shown, limit=limit_node)


def difference(image_a, image_b):
    with Image.open(image_a) as a, Image.open(image_b) as b:
        if a.size != b.size:
            return None
        return ImageStat.Stat(ImageChops.difference(a.convert("L"), b.convert("L"))).mean[0]


def no_worse(original, written, annotated=False, pages=None):
    """
    Problems of [written] against [original] in qpdf: none when it is no worse and has as many pages, or [pages] where its
    pages were changed; with the pages of the original, None where qpdf cannot count them.
    """
    # The written file may not be worse than the original: a clean original must stay clean, and qpdf warnings already
    # in the original may remain, but errors may never appear.
    # With --annotated, errors the original has may stay, as they do when a change is appended to its bytes, but no other.
    result_original = run("qpdf", "--check", original, stderr=subprocess.STDOUT)
    result_written = run("qpdf", "--check", written, stderr=subprocess.STDOUT)
    check_original, check_written = result_original.returncode, result_written.returncode
    kept_errors = annotated and check_original == 2 and check_written == 2 and \
        messages(result_written, written, pages is not None) <= messages(result_original, original, pages is not None)
    if (check_written not in (0, 3) and not kept_errors) or (check_original == 0 and check_written != 0):
        return [f"qpdf --check reports problems in the written file (exit {check_written}, original {check_original})"], None
    pages_original, pages_written = page_count(original), page_count(written)
    # With --annotated, where qpdf cannot count the original's pages, there is nothing to compare them with.
    pages_expected = pages_original if pages is None else pages
    if pages_written != pages_expected and not (annotated and pages_original is None):
        expected = f"original has {pages_original}" if pages is None else f"expected {pages}"
        return [f"page count {pages_written}, {expected}"], None
    return [], pages_original


def validate(original, written, annotated=False, renderers=RENDERERS):
    """Returns a list of problems; empty when the written file passes (with [annotated], see --annotated)."""
    problems, pages_original = no_worse(original, written, annotated)
    if problems:
        return problems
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
        changed = changed_annotations(original, written, counted)
        if changed:
            return [changed]
    problems = []
    work = tempfile.mkdtemp(prefix="roundtrip-")
    try:
        for renderer in renderers:
            images_original = render(renderer, original, pages, os.path.join(work, renderer, "original"), not annotated)
            if not images_original:
                continue  # the original itself does not render in this renderer; nothing to compare
            # The pages the renderer draws of the original: renderers may read a broken page tree differently.
            images_written = render(renderer, written, pages, os.path.join(work, renderer, "written"), not annotated)
            if len(images_written) < len(images_original):
                problems.append(f"{renderer}: rendered {len(images_written)} of {len(images_original)} pages")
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


def text_values(path):
    """The values of the text fields of [path] as the file holds them, by full name; None if qpdf cannot list them."""
    form = qpdf_json(path, "acroform")
    if form is None:
        return None
    return {field["fullname"]: text_of(field.get("value")) for field in form.get("fields", []) if field.get("fieldtype") == "/Tx"}


def text_of(value):
    """A string as qpdf's JSON gives it ("u:" text, "b:" hexadecimal bytes) as text; empty for none."""
    if not isinstance(value, str):
        return ""
    if value.startswith("b:"):
        data = bytes.fromhex(value[2:])
        return data[2:].decode("utf-16-be", "replace") if data[:2] == b"\xfe\xff" else data.decode("latin-1")
    return value[2:] if value.startswith("u:") else value


def read_fields(reader, path):
    """
    What [reader] ("pdfium" or "pdfjs") reads of the form fields of [path]: "values", the text fields' by name, and what
    tools/interop/fields-pdfium.py (at FILLED_DPI) or fields-pdfjs.mjs gives beside; None if it cannot read the file.
    """
    if reader == "pdfium":
        result = run(sys.executable, "-I", os.path.join(INTEROP, "fields-pdfium.py"), path, str(FILLED_DPI))
    else:
        result = run("node", f"--max-old-space-size={NODE_HEAP_MB}", os.path.join(INTEROP, "fields-pdfjs.mjs"), pdfjs_project(),
                     path, limit=limit_node)
    try:
        return json.loads(result.stdout)
    except ValueError:
        return None


def drawn_mask(image, distance=DRAWN):
    """The pixels of a gray [image] that are not paper: more than [distance] from white."""
    return image.point(lambda value: 255 if value < 255 - distance else 0)


def near_mask(mask):
    """The pixels within REACH of [mask]."""
    return mask.filter(ImageFilter.MaxFilter(2 * REACH + 1))


def shared_share(mask, other):
    """The share of [mask] that lies within REACH pixels of [other]; 1 when [mask] is empty."""
    total = mask.histogram()[255]
    return ImageChops.multiply(mask, near_mask(other)).histogram()[255] / total if total else 1.0


def added_mask(before, after):
    """The pixels drawn in the gray image [after] more than REACH pixels from anything [before] has, even faintly."""
    return ImageChops.multiply(drawn_mask(after), ImageChops.invert(near_mask(drawn_mask(before, FAINT))))


def filled_drawing(own, reference, was_empty):
    """
    The problem in how a renderer draws one filled widget, or None: [own] and [reference] are its and PDFium's gray images
    of the widget, each a pair, before and after. It must draw something new there, and that where PDFium does, within
    REACH pixels. A widget that [was_empty] must also keep what the form drew in it, such as its frame and the lines
    between its characters. Those are compared with the same renderer's before, not with PDFium's: each draws thin lines
    in a width of its own. One that had a value loses it, so its whole drawing is compared with PDFium's instead.
    """
    (before, after), (reference_before, reference_after) = own, reference
    drawn = drawn_mask(after)
    if not drawn.histogram()[255]:
        return "draws nothing"
    if not ImageChops.difference(drawn_mask(before), drawn).getbbox():
        return "draws what it drew before"
    if was_empty:
        kept = shared_share(drawn_mask(before), drawn_mask(after, FAINT))
        if kept < MIN_SHARED:
            return f"keeps {kept:.0%} of what the empty field had"
        added, expected = added_mask(before, after), added_mask(reference_before, reference_after)
        if not added.histogram()[255] or not expected.histogram()[255]:
            return "draws nothing new, or PDFium does not"
    else:
        added, expected = drawn, drawn_mask(reference_after)
    # What is added beside a line in one renderer may be clear of it in the other: each is looked for in all the other drew.
    covered, extra = shared_share(expected, drawn), shared_share(added, drawn_mask(reference_after))
    if covered < MIN_SHARED or extra < MIN_SHARED:
        return f"draws {covered:.0%} of what PDFium draws, and {extra:.0%} of its drawing is where PDFium draws"
    return None


def validate_filled(original, written, expected, renderers=RENDERERS):
    """Returns a list of problems; empty when [written] is [original] with the text fields [expected] filled in."""
    problems, pages_original = no_worse(original, written)
    if problems:
        return problems
    before, after = text_values(original), text_values(written)
    if before is None or after is None:
        return ["qpdf cannot list the text fields"]
    unknown = sorted(set(expected) - set(before))
    if unknown:
        return [f"the original has no text field {name}" for name in unknown]
    wanted = {**before, **expected}
    problems = [f"the file holds {name} = {after.get(name)!r}, not {value!r}" for name, value in wanted.items()
                if after.get(name) != value]
    problems += [f"the file has a text field {name} the original has not" for name in sorted(set(after) - set(wanted))]
    readers = {reader: read_fields(reader, written) for reader in ("pdfium", "pdfjs")}
    for reader, read in readers.items():
        if read is None:
            problems.append(f"{reader} cannot read the fields")
            continue
        problems += [f"{reader} reads {name} = {read['values'].get(name)!r}, not {value!r}" for name, value in expected.items()
                     if read["values"].get(name) != value]
    places = [(page, tuple(rect), not before[name]) for name, page, *rect in (readers["pdfium"] or {}).get("widgets", []) if name in expected]
    if not places:
        return problems + ["PDFium finds no widget of the filled fields"]
    pages = min(pages_original, max(MAX_PAGES, max(page for page, _, _ in places)))
    return problems + drawing_problems(original, written, places, pages, renderers)


def drawing_problems(original, written, places, pages, renderers):
    """
    Problems in how [renderers] draw the first [pages] pages of [written], filled in at [places] (page, pixel rectangle
    at FILLED_DPI, whether it was empty): as [original] outside them, and inside each as PDFium draws it, something new.
    """
    problems = []
    work = tempfile.mkdtemp(prefix="roundtrip-filled-")
    try:
        images = {(renderer, which): render(renderer, path, pages, os.path.join(work, renderer, which), dpi=FILLED_DPI, forms=True)
                  for renderer in dict.fromkeys(("pdfium", *renderers)) for which, path in (("original", original), ("written", written))}
        for renderer in renderers:
            originals, writtens = images[(renderer, "original")], images[(renderer, "written")]
            if len(writtens) < len(originals) or len(originals) < pages:
                problems.append(f"{renderer}: rendered {len(writtens)} of {len(originals)} pages")
                continue
            for number, (a, b) in enumerate(zip(originals, writtens), 1):
                with Image.open(a) as image_a, Image.open(b) as image_b:
                    image_a, image_b = image_a.convert("L"), image_b.convert("L")
                    if image_a.size != image_b.size:
                        problems.append(f"{renderer}: page {number} has a different size")
                        continue
                    outside_a, outside_b = image_a.copy(), image_b.copy()
                    for page, (left, top, right, bottom), was_empty in places:
                        if page != number:
                            continue
                        box = (left - FILLED_MARGIN, top - FILLED_MARGIN, right + FILLED_MARGIN, bottom + FILLED_MARGIN)
                        outside_a.paste(255, box)
                        outside_b.paste(255, box)
                        reference = []
                        for which in ("original", "written"):
                            with Image.open(images[("pdfium", which)][number - 1]) as image:
                                reference.append(image.convert("L").crop(box))
                        problem = filled_drawing((image_a.crop(box), image_b.crop(box)), reference, was_empty)
                        if problem:
                            problems.append(f"{renderer}: page {number}, the field at {box} {problem}")
                    diff = ImageStat.Stat(ImageChops.difference(outside_a, outside_b)).mean[0]
                    if diff > TOLERANCE:
                        problems.append(f"{renderer}: page {number} differs outside the filled fields (mean {diff:.1f} gray levels)")
    finally:
        shutil.rmtree(work)
    return problems


def signature_widgets(path):
    """
    The places of the signatures in [path], by their dictionaries: each a page number and its field's longer and shorter
    side in points, whichever way the page is turned. None if qpdf cannot tell.
    """
    listed, objects = qpdf_json(path, "pages"), qpdf_json(path, "qpdf")
    if not listed or not objects or len(objects) < 2:
        return None
    values = {key[len("obj:"):]: value.get("value") for key, value in objects[1].items() if key.startswith("obj:")}

    def resolved(value):
        return values.get(value) if isinstance(value, str) and REFERENCE.match(value) else value

    found = {}
    for number, page in enumerate(listed, 1):
        for reference in resolved((values.get(page["object"]) or {}).get("/Annots")) or []:
            widget = resolved(reference)
            if not isinstance(widget, dict) or widget.get("/Subtype") != "/Widget":
                continue
            field = widget if "/V" in widget else resolved(widget.get("/Parent")) or {}
            signature, box = field.get("/V"), resolved(widget.get("/Rect"))
            value = resolved(signature)
            if isinstance(value, dict) and "/ByteRange" in value and isinstance(box, list):
                left, bottom, right, top = (float(resolved(side)) for side in box)
                shorter, longer = sorted((abs(right - left), abs(top - bottom)))
                found[json.dumps(value, sort_keys=True)] = (number, longer, shorter)
    return found


def validate_signed(original, written, renderers=RENDERERS):
    """Returns a list of problems; empty when [written] is [original] with one signature more, which every renderer shows."""
    problems, _ = no_worse(original, written, annotated=True)
    if problems:
        return problems
    before, after = signature_widgets(original), signature_widgets(written)
    if before is None or after is None:
        return ["qpdf cannot list the signatures"]
    added = [place for signature, place in after.items() if signature not in before]
    if len(added) != 1:
        return [f"{len(added)} signatures added, not one"]
    page, longer, shorter = added[0]
    pages = min(max(MAX_PAGES, page), MAX_SIGNED_PAGES)
    if page > pages:
        return [f"the signature is on page {page}, past those checked"]
    work = tempfile.mkdtemp(prefix="roundtrip-signed-")
    boxes = {}
    try:
        for renderer in renderers:
            images = [render(renderer, path, pages, os.path.join(work, renderer, which), dpi=FILLED_DPI, forms=True)
                      for which, path in (("original", original), ("written", written))]
            if not images[0]:
                continue  # the original itself does not render in this renderer; nothing to compare
            if len(images[1]) < len(images[0]):
                problems.append(f"{renderer}: rendered {len(images[1])} of {len(images[0])} pages")
                continue
            for number, (a, b) in enumerate(zip(*images), 1):
                box = changed_box(a, b)
                if box is None:
                    problems.append(f"{renderer}: page {number} has a different size")
                elif number == page:
                    with Image.open(a) as image:
                        boxes[renderer] = (box, image.size)
                    if not box:
                        problems.append(f"{renderer}: page {number} does not show the signature")
                        continue
                    sides = sorted((box[2] - box[0], box[3] - box[1]))
                    limits = [side * FILLED_DPI / 72 + 2 * FILLED_MARGIN + 1 for side in (shorter, longer)]
                    if any(side > limit for side, limit in zip(sides, limits)):
                        problems.append(f"{renderer}: page {number} changed in {box}, more than the signature's field")
                elif box:
                    problems.append(f"{renderer}: page {number} changed in {box}, without a signature")
    finally:
        shutil.rmtree(work)
    reference, size = boxes.get("pdfium", ((), None))
    for renderer, (box, its_size) in boxes.items():
        # Some draw the page's media box and others its crop box, where the same place is elsewhere in the image.
        if box and reference and its_size == size and not (within(box, reference) or within(reference, box)):
            problems.append(f"{renderer}: draws the signature in {box}, PDFium in {reference}")
    return problems


def within(box, other):
    """
    Whether [box] lies in [other], give or take SIGNED_REACH pixels. A part of what a signature draws may look like what
    was there in one renderer and not in another, such as an empty field's frame, which PDFium leaves out.
    """
    return box[0] >= other[0] - SIGNED_REACH and box[1] >= other[1] - SIGNED_REACH and \
        box[2] <= other[2] + SIGNED_REACH and box[3] <= other[3] + SIGNED_REACH


def changed_box(image_a, image_b):
    """The box of the pixels that differ clearly between two gray images, () if none do; None if their sizes differ."""
    with Image.open(image_a) as a, Image.open(image_b) as b:
        if a.size != b.size:
            return None
        return ImageChops.difference(a.convert("L"), b.convert("L")).point(lambda value: 255 if value > DRAWN else 0).getbbox() or ()


def fill_with_qpdf(source, target, values, appearances=True):
    """
    [source] with its text fields [values] (full name to value) filled in by qpdf, which draws their appearances unless
    not [appearances], as [target]: a form filled in without the app, for the self-test.
    """
    listed = qpdf_json(source, "acroform")["fields"]
    widgets = objects_of(source, [field["object"] for field in listed if field["fullname"] in values])
    # qpdf lists widgets; a widget without a name of its own is a kid of the field.
    fields = {field["fullname"]: field["object"] if "/T" in widgets[field["object"]]["value"] else field["parent"]
              for field in listed if field["fullname"] in values}
    header, trailer = qpdf_json(source, "qpdf", "trailer")
    root = trailer["trailer"]["value"]["/Root"]
    found = objects_of(source, [root, *fields.values()])
    changed = {root: found[root]["value"]}
    form = changed[root]["/AcroForm"]
    if isinstance(form, str):
        changed[form] = objects_of(source, [form])[form]["value"]
        form = changed[form]
    form["/NeedAppearances"] = appearances
    for name, value in values.items():
        changed.setdefault(fields[name], found[fields[name]]["value"])["/V"] = "u:" + value
    update = os.path.join(os.path.dirname(target), "update.json")
    with open(update, "w", encoding="utf-8") as out:
        json.dump({"qpdf": [header, {f"obj:{key}": {"value": value} for key, value in changed.items()}]}, out)
    run("qpdf", source, f"--update-from-json={update}", *(["--generate-appearances"] if appearances else []), target)
    os.remove(update)
    return target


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
            # A note of its own: one like the first would stand in for it once that one changed.
            twice = add_note(annotated, os.path.join(work, "annotated-twice.pdf"), text="Second note")
            annotated_damages = {
                "no note added": rewritten,
                "note added and page 1 rotated": qpdf_copy(annotated, os.path.join(work, "annotated-rotated.pdf"), "--rotate=+90:1"),
                "two notes added": twice,
            }
            # A file whose page 1 has a note of another app keeps it as it was when one more is added.
            problems = validate(annotated, twice, annotated=True)
            if problems:
                failures += 1
                print(f"FAIL  {name}: a note added next to an existing one was rejected: {problems}")
                continue
            checked_damages.add("existing note changed")
            if not validate(annotated, change_first_note(twice, os.path.join(work, "changed.pdf")), annotated=True):
                failures += 1
                print(f"FAIL  {name}: an existing note changed while one more was added was accepted")
            if page_count(sample) > 1:
                damaged["last page dropped"] = qpdf_copy(
                    rewritten, os.path.join(work, "dropped.pdf"), "--pages", ".", f"1-{page_count(sample) - 1}", "--")
            for damage, path in damaged.items():
                checked_damages.add(damage)
                if not validate(sample, path):
                    failures += 1
                    print(f"FAIL  {name}: {damage} was accepted")
            # Each renderer on its own sees a drawing laid over page 1, at the page's own size: one that drew nothing, or
            # could not run, would let every damaged copy pass.
            overlaid = qpdf_copy(rewritten, os.path.join(work, "overlaid.pdf"), "--overlay", OVERLAY, "--to=1", "--from=1", "--")
            for renderer in RENDERERS:
                checked_damages.add(f"drawing over page 1 in {renderer}")
                if not validate(sample, overlaid, renderers=(renderer,)):
                    failures += 1
                    print(f"FAIL  {name}: a drawing over page 1 was accepted by {renderer}")
            for damage, path in annotated_damages.items():
                checked_damages.add(damage)
                if not validate(sample, path, annotated=True):
                    failures += 1
                    print(f"FAIL  {name}: {damage} was accepted as one note added")
        failures += filled_self_test(root, work, checked_damages) + drawing_self_test(checked_damages) \
            + signed_self_test(root, work, checked_damages)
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
                            "two notes added", "existing note changed"} | {f"drawing over page 1 in {renderer}" for renderer in RENDERERS} \
            | {f"signed form: {damage}" for damage in SIGNED_DAMAGES} | {f"filled form: {damage}" for damage in FILLED_DAMAGES} | {f"filled field: {damage}" for damage in DRAWING_DAMAGES}
        if checked_damages != expected_damages:
            print(f"FAIL  self-test exercised only {sorted(checked_damages)}")
            return 1
        if failures:
            return 1
        print(f"OK    self-test: {len(samples)} faithful rewrites pass, with and without a note added; "
              "truncated, rotated and shortened copies fail, and so do copies with no note or two, "
              "or with one more note and the existing one changed; "
              f"a drawing over page 1 fails in each of {', '.join(RENDERERS)}; "
              "a filled form passes, and fails with another value, without appearances, unchanged or drawn over; "
              "a filled field passes with lines of another width or spread over two pixels, and fails with its lines gone, its text elsewhere, other, "
              "missing or added to, or an old value left; "
              "a signed form passes, and fails without its signature, or with it not shown, drawn over or on another page too")
        return 0
    finally:
        shutil.rmtree(work)


FILLED_FORM = os.path.join("forms", "irs-w9-2024.pdf")
FILLED_DAMAGES = ("another value", "no appearances", "unchanged", "drawn over")


def filled_self_test(root, work, checked):
    """
    A real form filled in by qpdf must pass --filled; one checked against another value, filled in without appearances,
    left unchanged or drawn over must fail. Returns the number of failures, and adds what it exercised to [checked].
    """
    original = os.path.join(root, FILLED_FORM)
    values = {"topmostSubform[0].Page1[0].f1_01[0]": "Dana Levi"}
    filled = fill_with_qpdf(original, os.path.join(work, "filled.pdf"), values)
    problems = validate_filled(original, filled, values)
    if problems:
        print(f"FAIL  {FILLED_FORM}: a form filled in by qpdf was rejected: {problems}")
        return 1
    damaged = {
        "another value": (filled, {name: "Ana" for name in values}),
        "no appearances": (fill_with_qpdf(original, os.path.join(work, "no-appearances.pdf"), values, appearances=False), values),
        "unchanged": (original, values),
        "drawn over": (qpdf_copy(filled, os.path.join(work, "filled-overlaid.pdf"), "--overlay", OVERLAY, "--to=1", "--from=1", "--"), values),
    }
    failures = 0
    for damage, (path, expected) in damaged.items():
        checked.add(f"filled form: {damage}")
        if not validate_filled(original, path, expected):
            failures += 1
            print(f"FAIL  {FILLED_FORM}: a filled form with {damage} was accepted")
    return failures


SIGNED_DAMAGES = ("unsigned", "not shown", "drawn over", "shown elsewhere too")


def signed_self_test(root, work, checked):
    """
    A signature pasted into a real form, by qpdf, must pass --signed, though it signs nothing: only what shows counts here.
    Without it, without its appearance, or with more drawn than it, the form must fail. Returns the number of failures.
    """
    original = os.path.join(root, FILLED_FORM)
    signed = sign_with_qpdf(original, os.path.join(work, "signed.pdf"))
    problems = validate_signed(original, signed)
    if problems:
        print(f"FAIL  {FILLED_FORM}: a signed form was rejected: {problems}")
        return 1
    damaged = {
        "unsigned": original,
        "not shown": sign_with_qpdf(original, os.path.join(work, "signed-hidden.pdf"), drawing=""),
        "drawn over": qpdf_copy(signed, os.path.join(work, "signed-overlaid.pdf"), "--overlay", OVERLAY, "--to=1", "--from=1", "--"),
        "shown elsewhere too": qpdf_copy(signed, os.path.join(work, "signed-twice.pdf"), "--overlay", signed, "--to=2", "--from=1", "--"),
    }
    failures = 0
    for damage, path in damaged.items():
        checked.add(f"signed form: {damage}")
        if not validate_signed(original, path):
            failures += 1
            print(f"FAIL  {FILLED_FORM}: a signed form, {damage}, was accepted")
    return failures


def sign_with_qpdf(source, target, drawing="0 0.3 0.8 rg 0 0 200 50 re f"):
    """[source] with a field on page 1 that has a signature dictionary, and shows [drawing]."""
    page = qpdf_json(source, "pages")[0]["object"]
    content = objects_of(source, [page])[page]["value"]
    annotations = content.get("/Annots", [])
    if isinstance(annotations, str):
        annotations = objects_of(source, [annotations])[annotations]["value"]
    root = qpdf_json(source, "qpdf", "trailer")[1]["trailer"]["value"]["/Root"]
    form = objects_of(source, [root])[root]["value"]["/AcroForm"]
    fields = objects_of(source, [form])[form]["value"]
    signature = {"/Type": "/Sig", "/ByteRange": [0, 1, 2, 3], "/Contents": "b:00"}
    look = {"stream": {"dict": {"/Type": "/XObject", "/Subtype": "/Form", "/BBox": [0, 0, 200, 50]},
                       "data": base64.b64encode(drawing.encode()).decode()}}
    widget = {"/Type": "/Annot", "/Subtype": "/Widget", "/FT": "/Sig", "/T": "u:Signed", "/F": 4, "/Rect": [100, 300, 300, 350],
              "/V": "90001 0 R", "/AP": {"/N": "90002 0 R"}}
    content = {**content, "/Annots": [*annotations, "90003 0 R"]}
    objects = {f"obj:{page}": {"value": content}, "obj:90001 0 R": {"value": signature}, "obj:90002 0 R": look,
               "obj:90003 0 R": {"value": widget}, f"obj:{form}": {"value": {**fields, "/Fields": [*fields["/Fields"], "90003 0 R"]}}}
    update = target + ".json"
    with open(update, "w", encoding="utf-8") as f:
        json.dump({"version": 2, "parameters": {}, "qpdf": [{"jsonversion": 2, "pushedinheritedpageresources": False,
                                                              "calledgetallpages": False, "maxobjectid": 90003}, objects]}, f)
    return qpdf_copy(source, target, f"--update-from-json={update}")


DRAWING_DAMAGES = ("lines gone", "text elsewhere", "other text", "part of the text", "more text", "no text", "old value left")


def field_image(text="", line=1, left=8, frame=True, gray=180):
    """A gray image of a comb field of eight boxes with [gray] lines [line] pixels wide, holding [text] from [left] on."""
    image = Image.new("L", (170, 28), 255)
    draw = ImageDraw.Draw(image)
    if frame:
        for x in range(2, 170, 20):
            draw.rectangle((x, 2, x + line - 1, 25), fill=gray)
        for y in (2, 25 - line):
            draw.rectangle((2, y, 162 + line - 1, y + line - 1), fill=gray)
    for index, bars in enumerate(text):
        # Each character is a few strokes of its own: no font is needed.
        for stroke in range(4):
            if int(bars, 16) >> stroke & 1:
                draw.rectangle((left + index * 20 + stroke * 3, 8, left + index * 20 + stroke * 3, 18), fill=0)
    return image


def drawing_self_test(checked):
    """How one filled field is compared, on drawings of one: returns the failures, and adds what it exercised to [checked]."""
    reference = (field_image(), field_image("5a93"))
    failures = 0
    faithful = {
        "wider than PDFium's": ((field_image(line=4), field_image("5a93", line=4)), reference),
        "thinner than PDFium's": (reference, (field_image(line=4), field_image("5a93", line=4))),
        "spread over two pixels once filled": ((field_image(), field_image("5a93", line=2, gray=218)), reference),
        "spread over two pixels before": ((field_image(line=2, gray=218), field_image("5a93")), reference),
    }
    for lines, (own, others) in faithful.items():
        problem = filled_drawing(own, others, was_empty=True)
        if problem:
            failures += 1
            print(f"FAIL  a filled field with lines {lines} was rejected: {problem}")
    damaged = {
        "lines gone": (field_image("5a93", frame=False), True),
        "text elsewhere": (field_image("5a93", left=28), True),
        "other text": (field_image("a56c"), True),
        "part of the text": (field_image("5a9"), True),
        "more text": (field_image("5a93f"), True),
        "no text": (field_image(), True),
        "old value left": (field_image("5a93ff"), False),
    }
    for damage, (after, was_empty) in damaged.items():
        checked.add(f"filled field: {damage}")
        before = field_image() if was_empty else field_image("ffffff")
        if not filled_drawing((before, after), reference, was_empty):
            failures += 1
            print(f"FAIL  a filled field with {damage} was accepted")
    return failures


def truncate(source, target):
    with open(source, "rb") as f:
        data = f.read()
    with open(target, "wb") as f:
        f.write(data[: len(data) * 2 // 3])
    return target


def add_note(source, target, text="Note"):
    """Writes [source] with a note saying [text] added to page 1, through qpdf's JSON update; returns [target]."""
    page = qpdf_json(source, "pages")[0]["object"]
    header, objects = qpdf_json(source, "qpdf", page)
    note = f"{header['maxobjectid'] + 1} 0 R"
    value = dict(objects[f"obj:{page}"]["value"])
    update = {f"obj:{note}": {"value": {"/Type": "/Annot", "/Subtype": "/Text", "/Rect": [10, 10, 30, 30], "/Contents": f"u:{text}"}}}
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


def change_first_note(source, target):
    """Writes [source] with the text of the first note of page 1 changed, through qpdf's JSON update; returns [target]."""
    page = qpdf_json(source, "pages")[0]["object"]
    header, objects = qpdf_json(source, "qpdf", page)
    annots = objects[f"obj:{page}"]["value"]["/Annots"]
    if isinstance(annots, str):
        annots = qpdf_json(source, "qpdf", annots)[1][f"obj:{annots}"]["value"]
    notes = qpdf_json(source, "qpdf", *annots)[1]
    first = next(r for r in annots if notes[f"obj:{r}"]["value"].get("/Subtype") == "/Text")
    value = dict(notes[f"obj:{first}"]["value"], **{"/Contents": "u:Changed"})
    update_file = target + ".json"
    with open(update_file, "w") as f:
        json.dump({"qpdf": [header, {f"obj:{first}": {"value": value}}]}, f)
    run("qpdf", source, f"--update-from-json={update_file}", target)
    os.remove(update_file)
    return target


def qpdf_copy(source, target, *options):
    run("qpdf", source, *options, target)
    return target


def main(args):
    if args == ["--self-test"]:
        return self_test()
    if args[:1] == ["--filled"] and len(args) == 4:
        with open(args[3], encoding="utf-8") as values:
            problems = validate_filled(args[1], args[2], json.load(values))
        for problem in problems:
            print(f"FAIL  {problem}")
        if not problems:
            print(f"OK    {args[2]} is {args[1]} filled in")
        return 1 if problems else 0
    signed = args[:1] == ["--signed"]
    annotated = args[:1] == ["--annotated"]
    if annotated or signed:
        args = args[1:]
    if len(args) != 2:
        print(__doc__)
        return 2
    problems = validate_signed(*args) if signed else validate(*args, annotated=annotated)
    if problems:
        for problem in problems:
            print(f"FAIL  {problem}")
        return 1
    print(f"OK    {args[1]} is a faithful copy of {args[0]}")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
