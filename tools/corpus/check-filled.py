#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 The Papricot Authors
# SPDX-License-Identifier: AGPL-3.0-or-later
"""Validates the forms filled in on each connected device (docs/adr/0050-fill-mode.md, 0055-saving-filled-forms.md).

FillFormEndToEndTest fills in real forms of the corpus through the app, as a reader does, saves them, and leaves them with
the values it typed (NAME.json beside NAME.pdf, by full field name) in /data/local/tmp/papricot-filled, under their path in
the corpus. This script pulls them and checks each against its original with `roundtrip.py --filled`: no worse in qpdf,
the values in the file and as PDFium and pdf.js read them, the pages drawn as before around the filled fields in
Poppler, Ghostscript, PDFium and pdf.js, and the filled fields drawn alike in each.

CorpusFormsTest fills every field of every form of the corpus, and leaves them in /data/local/tmp/papricot-filled-corpus
with what the engine says each field holds (NAME.json) and its images of the pages before and after. In each form:
  - qpdf finds the file no worse than the original;
  - the file, PDFium and pdf.js have in every field what the engine has;
  - no reader is left to draw the fields itself (/NeedAppearances), but in a signed form, where that stays as it is;
  - every field that got a value shows something new, and each reader draws in it what the engine does;
  - around the fields, each reader draws the pages as before.
SignedFormTest fills in a signed form and saves it twice, in /data/local/tmp/papricot-signed-form: `pdfsig` must find the
signatures of each file valid, over all but what was appended.
What another reader does in its own way is listed in filled-known-differences.tsv (path, reader, fields, reason); any other
difference fails, and so does a listed one that no longer occurs.

Usage: check-filled.py   (devices from `adb devices`; run after the device tests)
       check-filled.py --corpus FOLDER   (the forms of CorpusFormsTest in FOLDER, already pulled)
"""

import collections
import concurrent.futures
import gzip
import json
import os
import re
import shutil
import subprocess
import sys
import tempfile

# Importing a sibling script must not leave a bytecode cache in the source tree.
sys.dont_write_bytecode = True
HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
from PIL import Image, ImageChops, ImageDraw, ImageStat  # noqa: E402
from fetch import corpus_dir  # noqa: E402
from roundtrip import (DRAWN, FAINT, FILLED_DPI, FILLED_MARGIN, MIN_SHARED, REACH, RENDERERS, no_worse, qpdf_json, read_fields,  # noqa: E402
                       render, shared_share, text_of, validate_filled)

ROOT = os.path.dirname(os.path.dirname(HERE))
ADB = os.path.join(os.environ.get("ANDROID_HOME") or os.path.expanduser("~/Android/Sdk"), "platform-tools", "adb")
ON_DEVICE = "/data/local/tmp/papricot-filled"
PULLED = os.path.join(ROOT, "build", "corpus-filled")
CORPUS_ON_DEVICE = "/data/local/tmp/papricot-filled-corpus"
CORPUS_PULLED = os.path.join(ROOT, "build", "corpus-filled-all")
SIGNED_ON_DEVICE = "/data/local/tmp/papricot-signed-form"
SIGNED_PULLED = os.path.join(ROOT, "build", "signed-form")
KNOWN = os.path.join(HERE, "filled-known-differences.tsv")
MIN_FORMS = 140
# The engine draws beside the readers, from the images its test left.
ENGINE = "engine"
# How far inside its rectangle, in pixels, a field is compared, clear of its border.
BORDER = 3
# How far from its ground the engine draws at least the thinnest gray lines, which others draw in full.
HARDLY_SEEN = 8
# The least share of a field's pixels that its ground has.
MIN_GROUND = 0.1
# As many pixels of a single letter may be drawn otherwise.
FEW = 5
# The least that shows of a field, in points, for its text to be seen.
MIN_SIDE = 2
# How far a page may lie from the engine's, and how high the strips of it are that tell.
MAX_SHIFT = 3
STRIP = 60
# So few pixels are the edges of something beside a field, or of its border.
SPECKS = 10
# The annotation flags that keep a field off the screen (invisible, hidden, no view), and the one that has it printed,
# without which Ghostscript does not draw it.
NOT_SHOWN = 1 | 2 | 32
PRINTED = 4
# The identifier of a saved file, the second, written in hexadecimal or as text.
SAVED_ID = re.compile(rb"/ID\s*\[\s*<[0-9A-Fa-f]*>\s*(?:<[0-9A-Fa-f]*>|\((?:\\.|[^\\)])*\))\s*\]", re.DOTALL)


def devices():
    out = subprocess.run([ADB, "devices"], stdout=subprocess.PIPE, text=True, check=True).stdout
    return [line.split()[0] for line in out.splitlines()[1:] if line.strip().endswith("\tdevice")]


def pull(serial, on_device=ON_DEVICE, pulled=PULLED):
    """Pulls the device's filled forms; returns the folder they are in, or None if the device has none."""
    target = os.path.join(pulled, serial)
    shutil.rmtree(target, ignore_errors=True)
    os.makedirs(os.path.dirname(target), exist_ok=True)
    result = subprocess.run([ADB, "-s", serial, "pull", on_device, target], stdout=subprocess.DEVNULL,
                            stderr=subprocess.PIPE, text=True)
    return target if result.returncode == 0 and os.path.isdir(target) else None


def filled_forms(folder):
    """Each filled form in [folder]: its path in the corpus, the file, and the values it must hold."""
    for directory, _, names in os.walk(folder):
        for name in sorted(names):
            if not name.endswith(".pdf"):
                continue
            path = os.path.join(directory, name)
            with open(path[:-len(".pdf")] + ".json", encoding="utf-8") as values:
                yield os.path.relpath(path, folder), path, json.load(values)


def file_fields(path):
    """
    The widgets of [path] as the file has them, by object number: (what the field holds, as the engine says it, flags); and
    whether it leaves drawing the fields to readers, which only a signed form may.
    """
    form = qpdf_json(path, "acroform")
    if form is None:
        return None, False
    found = {}
    signed = any(field["fieldtype"] == "/Sig" and field["value"] for field in form["fields"])
    for field in form["fields"]:
        value = field["value"]
        if field["fieldtype"] == "/Ch":
            held = [text_of(one) for one in (value if isinstance(value, list) else [value]) if one is not None]
        elif field["fieldtype"] == "/Btn":
            held = value[1:] if isinstance(value, str) else ""
        else:
            held = text_of(value)
        found[int(field["annotation"]["object"].split()[0])] = held, field["annotation"]["annotationflags"]
    return found, form["needappearances"] and not signed


def held_problems(written, fields):
    """
    Where the file, PDFium or pdf.js has something else than the engine in one of [fields] of [written], as (reader, field,
    what); and whether the file leaves drawing the fields to readers.
    """
    problems = []
    in_file, needs_appearances = file_fields(written)
    pdfium, pdfjs = read_fields("pdfium", written), read_fields("pdfjs", written)
    missing = [reader for reader, read in (("file", in_file), ("pdfium", pdfium), ("pdfjs", pdfjs)) if read is None]
    if missing:
        return [(reader, "", "cannot read the fields") for reader in missing], needs_appearances
    by_name = collections.defaultdict(list)
    for name, page, held, *place in pdfium["fields"]:
        by_name[name, page].append((held, place))
    for field in fields:
        kind, value, number = field["kind"], field["value"], field["object"]
        is_on = value == field["on"]
        chosen = value if kind == "ListBox" else [value] if value else []

        def compare(reader, held, expected):
            if held != expected:
                problems.append((reader, field["name"], f"holds {held!r}, not {expected!r}"))

        held = in_file.get(number, (None, 0))[0]
        if kind in ("ComboBox", "ListBox"):
            compare("file", [one for one in held or [] if one], chosen)
        elif kind != "Text":
            compare("file", held == field["on"], is_on)
        else:
            compare("file", held, value)
        held = pdfjs["fields"].get(str(number))
        if kind in ("ComboBox", "ListBox"):
            held = [one for one in held or [] if one]
        compare("pdfjs", held, is_on if field["on"] is not None else value if kind == "Text" else chosen)
        # PDFium does not say which object a widget is: the one in the same place is.
        left, top = (edge * FILLED_DPI / 72 for edge in field["area"][:2])
        beside = by_name[field["name"], field["page"]]
        held = min(beside, key=lambda one: abs(one[1][0] - left) + abs(one[1][1] - top))[0] if beside else None
        expected = is_on if field["on"] is not None else field["shown"] if kind == "ListBox" else value
        # Fields a file wrongly gives the same name are one to PDFium, which has the value of one of them, and it goes by how
        # buttons are drawn, which in some files is not what their field holds until it is filled in.
        if field["on"] is not None and value == field["before"]:
            continue
        if not any(other["value"] == held for other in fields if other["name"] == field["name"] and other["object"] != number and kind == "Text"):
            compare("pdfium", held, expected)
    return problems, needs_appearances


def engine_image(written, which, page):
    path = f"{written[:-len('.pdf')]}-{which}-{page}.pgm.gz"
    with gzip.open(path) as packed, Image.open(packed) as image:
        return image.convert("L")


def ink(image, ground, distance=DRAWN):
    """What is drawn on a gray [image] of a field: the pixels [distance] from its [ground]."""
    return image.point(lambda value: 255 if abs(value - ground) > distance else 0)


def gray(path):
    with Image.open(path) as image:
        return image.convert("L")


def shift_of(image, reference):
    """
    How far right and down of where [reference], the engine's image of a page, has it, [image], a reader's, has the same
    page: readers round where a page lies on the pixel grid in their own ways, up to MAX_SHIFT pixels apart.
    """
    size = reference.size
    # A few strips of the page tell.
    strips = [(0, size[1] * part // 8, size[0], size[1] * part // 8 + STRIP) for part in (1, 3, 5, 7)]

    def apart(shift):
        x, y = shift
        return sum(ImageStat.Stat(ImageChops.difference(
            image.crop((left + x, top + y, right + x, bottom + y)), reference.crop((left, top, right, bottom)))).sum[0]
            for left, top, right, bottom in strips)

    steps = range(-MAX_SHIFT, MAX_SHIFT + 1)
    # Not moved, if that is as good as any.
    return min(((x, y) for x in steps for y in steps), key=lambda shift: (apart(shift), abs(shift[0]) + abs(shift[1])))


def within(mask):
    """[mask] without what lies in its outer REACH pixels, which are there to find what is drawn near them."""
    inner = Image.new("L", mask.size, 0)
    box = (REACH, REACH, mask.width - REACH, mask.height - REACH)
    inner.paste(mask.crop(box), box)
    return inner


def is_apart(mask, share):
    """Whether more of [mask] than letters differ by is not in the [share] of it that another image has too."""
    return share < MIN_SHARED and (1 - share) * mask.histogram()[255] > FEW


def is_new(before, after):
    """Whether [after] shows something else than [before], gray images of the inside of a field with REACH pixels around it."""
    return within(ImageChops.difference(before, after).point(lambda value: 255 if value > DRAWN else 0)).getbbox() is not None


def shown_problem(after, reference):
    """
    What is wrong with how a reader draws a field that was filled in, or None: [after] is its gray image of the inside of the
    field with REACH pixels around it, and [reference] the engine's. It must draw all that the engine draws and nothing else,
    within REACH pixels: lines and letters differ by that much between readers.
    """
    # The gray most of the field has, and what the reader has there, as each turns colors into gray in its own way.
    pixels = reference.histogram()
    ground = pixels.index(max(pixels))
    pixels = after.histogram()
    own_ground = min((value for value, count in enumerate(pixels) if count >= sum(pixels) * MIN_GROUND),
                     key=lambda value: abs(value - ground), default=ground)
    own, expected = within(ink(after, own_ground)), within(ink(reference, ground))
    # A thin line one reader draws in one row of pixels another spreads over two, each half as dark, or hardly shows.
    covered = shared_share(expected, ink(after, own_ground, FAINT))
    extra = shared_share(own, ink(reference, ground, HARDLY_SEEN))
    if is_apart(expected, covered) or is_apart(own, extra):
        return f"draws {covered:.0%} of what the engine draws, and {extra:.0%} of its drawing is where the engine draws"
    return None


def is_visible(field):
    """Whether there is anything to see of [field]: some fields are points, or lie off the page, before its left or top edge."""
    left, top, right, bottom = field["area"]
    return min(right, right - left) >= MIN_SIDE and min(bottom, bottom - top) >= MIN_SIDE


def inside(field):
    """The pixels inside [field], without its border, which readers draw in widths of their own, and REACH pixels around."""
    left, top, right, bottom = (edge * FILLED_DPI / 72 for edge in field["area"])
    edge = min(BORDER, (right - left) / 6, (bottom - top) / 6)
    left, top, right, bottom = int(left + edge), int(top + edge), int(right - edge) + 1, int(bottom - edge) + 1
    return left - REACH, top - REACH, max(right, left + 1) + REACH, max(bottom, top + 1) + REACH


def drawn_problems(original, written, fields, changed, renderers):
    """
    Where the engine or one of [renderers] does not show what was filled into [changed], or draws the pages otherwise around
    [fields], all of the form's, as (reader, field, what).
    """
    pages = max(field["page"] for field in changed)
    work = tempfile.mkdtemp(prefix="filled-")
    try:
        jobs = [(renderer, which, path) for renderer in renderers for which, path in (("before", original), ("after", written))]
        with concurrent.futures.ThreadPoolExecutor(max_workers=len(renderers)) as pool:
            images = pool.map(lambda job: render(job[0], job[2], pages, os.path.join(work, *job[:2]), dpi=FILLED_DPI, forms=True), jobs)
            drawn = {job[:2]: paths for job, paths in zip(jobs, images)}
        return [problem for reader in (ENGINE, *renderers) for problem in reader_problems(reader, drawn, written, fields, changed, pages)]
    finally:
        shutil.rmtree(work)


def reader_problems(reader, drawn, written, fields, changed, pages):
    """The problems of [drawn_problems] in one [reader], the images of which are in [drawn], by reader and before or after."""
    problems = []
    if reader != ENGINE:
        count = min(len(drawn[reader, which]) for which in ("before", "after"))
        if count < pages:
            return [(reader, "", f"draws {count} of {pages} pages")]
    for page in sorted({field["page"] for field in changed}):
        reference = engine_image(written, "after", page)
        if reader == ENGINE:
            before, after = engine_image(written, "before", page), reference
        else:
            before, after = (gray(drawn[reader, which][page - 1]) for which in ("before", "after"))
        if before.size != after.size or abs(after.width - reference.width) > 1 or abs(after.height - reference.height) > 1:
            problems.append((reader, "", f"page {page} has another size"))
            continue
        x, y = shift_of(after, reference)
        # By name, as a button turned on may have been drawn as on before, with another one of its group.
        news = collections.defaultdict(bool)
        for field in changed:
            # Ghostscript draws what is printed.
            if field["page"] == page and (reader != "ghostscript" or field["flags"] & PRINTED):
                box = inside(field)
                own = (box[0] + x, box[1] + y, box[2] + x, box[3] + y)
                news[field["name"]] |= is_new(before.crop(own), after.crop(own))
                problem = shown_problem(after.crop(own), reference.crop(box))
                if problem:
                    problems.append((reader, field["name"], problem))
        problems += [(reader, name, "draws nothing new") for name, new in news.items() if not new]
        for field in fields:
            if field["page"] == page:
                left, top, right, bottom = (edge * FILLED_DPI / 72 for edge in field["area"])
                box = (int(left) - FILLED_MARGIN, int(top) - FILLED_MARGIN, int(right) + 1 + FILLED_MARGIN, int(bottom) + 1 + FILLED_MARGIN)
                before.paste(255, box)
                after.paste(255, box)
        count = ImageChops.difference(before, after).point(lambda value: 255 if value > DRAWN else 0).histogram()[255]
        if count > SPECKS:
            problems.append((reader, "", f"page {page} differs around the fields in {count} pixels"))
    return problems


def form_problems(original, written, renderers=RENDERERS):
    """The problems of the filled form [written], as (reader, field, what)."""
    worse, _ = no_worse(original, written)
    if worse:
        return [("file", "", problem) for problem in worse]
    with open(written[:-len(".pdf")] + ".json", encoding="utf-8") as described:
        described = json.load(described)
    fields = [{**field, "page": page["page"]} for page in described["pages"] for field in page["fields"]]
    problems, needs_appearances = held_problems(written, [field for field in fields if field["kind"] not in ("PushButton", "Signature")])
    if needs_appearances:
        problems.append(("file", "", "leaves drawing the fields to readers"))
    flags = {number: flags for number, (_, flags) in (file_fields(written)[0] or {}).items()}
    # One that lost its value shows nothing new; all the buttons of a group are compared, as one is on and the others off.
    changed = [{**field, "flags": flags.get(field["object"], 0)} for field in fields if field["value"] != field["before"] and field["value"]]
    changed = [field for field in changed if not field["flags"] & NOT_SHOWN and is_visible(field)]
    return problems + (drawn_problems(original, written, fields, changed, renderers) if changed else [])


def self_test():
    """Whether the comparison of drawings tells a field filled in as the engine does from one that is not; prints it if not."""
    def field(text, at=(12, 10)):
        image = Image.new("L", (120, 40), 230)
        ImageDraw.Draw(image).text(at, text, fill=0)
        return image

    empty, filled = field(""), field("Ana 1")
    wrong = [name for name, after, is_right in (
        ("the same text", filled, True),
        ("the text a pixel lower", field("Ana 1", (12, 11)), True),
        ("nothing", empty, False),
        ("another text", field("Bob 22"), False),
        ("the text elsewhere", field("Ana 1", (60, 10)), False),
        ("more than the text", field("Ana 1 and more"), False),
    ) if (is_new(empty, after) and shown_problem(after, filled) is None) != is_right]
    for name in wrong:
        print(f"FAIL  self-test: a field drawn with {name} is judged wrongly")
    return not wrong


def known_differences():
    """The differences listed: (path, reader) to the fields, as a pattern, that all of their problems are in."""
    known = {}
    with open(KNOWN, encoding="utf-8") as listed:
        for line in listed:
            line = line.rstrip("\n")
            if not line.strip() or line.startswith("#"):
                continue
            fields = line.split("\t")
            if len(fields) != 4:
                raise SystemExit(f"A known difference needs a path, a reader, fields and a reason: {line}")
            known[fields[0], fields[1]] = re.compile(fields[2])
    return known


def same_file(a, b):
    """Whether two files are the same but for the identifier each gets when it is saved."""
    with open(a, "rb") as file_a, open(b, "rb") as file_b:
        return SAVED_ID.sub(b"", file_a.read()) == SAVED_ID.sub(b"", file_b.read())


def signature_problems(path):
    """What is wrong with the signatures of [path], a form signed once, as Poppler checks them."""
    said = subprocess.run(["pdfsig", "-nocert", path], stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True).stdout
    valid = said.count("Signature Validation: Signature is Valid.")
    return [] if valid == 1 and said.count("Signature #") == 1 else [f"pdfsig finds {valid} valid signatures, not 1:\n{said}"]


def check_signed(folder):
    """Checks the signed forms in [folder]; returns whether they are as they should be, and a tampered one is not."""
    names = sorted(name for name in os.listdir(folder) if name.endswith(".pdf")) if folder else []
    if names != ["filled-once.pdf", "filled-twice.pdf", "original.pdf"]:
        print("FAIL  a device has no signed forms; SignedFormTest must run first")
        return False
    problems = [f"{name}: {problem}" for name in names for problem in signature_problems(os.path.join(folder, name))]
    problems += [f"{name}: qpdf: {problem}" for name in names[:2]
                 for problem in no_worse(os.path.join(folder, "original.pdf"), os.path.join(folder, name))[0]]
    with tempfile.TemporaryDirectory(prefix="signed-") as work, open(os.path.join(folder, names[1]), "rb") as filled:
        tampered = os.path.join(work, "tampered.pdf")
        with open(tampered, "wb") as out:
            out.write(filled.read().replace(b"(Your name)", b"(Their nam)", 1))
        if not signature_problems(tampered):
            problems.append("self-test: a signed form changed in what was signed was called valid")
    for problem in problems:
        print(f"FAIL  signed form: {problem}")
    if not problems:
        print("OK    a signed form filled in and saved, once and twice, keeps its signature valid")
    return not problems


def check_corpus(folders):
    """Checks the forms of CorpusFormsTest in [folders], one for each device; returns whether all are as they should be."""
    corpus, jobs = corpus_dir(), collections.OrderedDict()
    # Devices mostly write the same files, which are checked once.
    for folder in folders:
        found = sorted(os.path.relpath(os.path.join(directory, name), folder)
                       for directory, _, names in os.walk(folder) for name in names if name.endswith(".pdf"))
        if len(found) < MIN_FORMS:
            print(f"FAIL  {folder} has {len(found)} filled forms, expected at least {MIN_FORMS}; CorpusFormsTest must run first")
            return False
        for form in found:
            path = os.path.join(folder, form)
            if not any(same_file(path, other) for other in jobs.get(form, [])):
                jobs.setdefault(form, []).append(path)
    pairs = [(form, path) for form, paths in jobs.items() for path in paths]
    known, happened, failed = known_differences(), set(), 0

    def problems_of(pair):
        try:
            return form_problems(os.path.join(corpus, pair[0]), pair[1])
        except subprocess.TimeoutExpired:
            return [("file", "", "a validator timed out")]

    # The largest forms first, so that none is left running alone at the end.
    pairs.sort(key=lambda pair: -os.path.getsize(pair[1]))
    with concurrent.futures.ThreadPoolExecutor(max_workers=max(1, (os.cpu_count() or 2) // 2)) as pool:
        for (form, path), problems in zip(pairs, pool.map(problems_of, pairs)):
            for reader, field, what in problems:
                pattern = known.get((form, reader))
                if pattern and pattern.fullmatch(field):
                    happened.add((form, reader))
                    continue
                failed += 1
                print(f"FAIL  {form}: {reader}: {field or 'the form'}: {what}")
    for form, reader in sorted(set(known) - happened):
        failed += 1
        print(f"FAIL  {form}: {reader} has it alike now: take it out of {os.path.basename(KNOWN)}")
    if not failed:
        print(f"OK    {len(pairs)} forms with every field filled in, {len(known)} known differences")
    return not failed


def main(args):
    if not self_test():
        return 1
    if len(args) == 2 and args[0] == "--corpus":
        return 0 if check_corpus([args[1]]) else 1
    if args:
        print(__doc__)
        return 2
    serials = devices()
    if not serials:
        print("No device or emulator connected.", file=sys.stderr)
        return 1
    corpus = corpus_dir()
    failed = False
    for serial in serials:
        folder = pull(serial)
        forms = list(filled_forms(folder)) if folder else []
        if not forms:
            print(f"FAIL  {serial} has no filled forms; FillFormEndToEndTest must run first")
            return 1
        for relative, written, values in forms:
            try:
                problems = validate_filled(os.path.join(corpus, relative), written, values)
            except subprocess.TimeoutExpired:
                problems = ["a validator timed out"]
            for problem in problems:
                print(f"FAIL  {serial} {relative}: {problem}")
            if problems:
                failed = True
            else:
                print(f"OK    {serial} {relative}: {len(values)} fields filled in")
    folders = [pull(serial, CORPUS_ON_DEVICE, CORPUS_PULLED) for serial in serials]
    if None in folders:
        print("FAIL  a device has no forms of CorpusFormsTest, which must run first")
        return 1
    signed = [check_signed(pull(serial, SIGNED_ON_DEVICE, SIGNED_PULLED)) for serial in serials]
    return 0 if check_corpus(folders) and all(signed) and not failed else 1


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
