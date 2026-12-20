#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 The Papricot Authors
# SPDX-License-Identifier: AGPL-3.0-or-later
"""Checks that the corpus's real forms exercise what sources.json says each one does, and that every kind of form
feature is exercised by at least two of them (docs/adr/0049-forms-in-the-engine.md).

What a form exercises is read with qpdf, an independent PDF implementation, so a listed kind that a file does not
have, or one it has but does not list, fails the check.
"""

import json
import os
import re
import resource
import subprocess
import sys

# Importing a sibling script must not leave a bytecode cache in the source tree.
sys.dont_write_bytecode = True
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from fetch import corpus_dir  # noqa: E402

HERE = os.path.dirname(os.path.abspath(__file__))
SET = "forms"
KINDS = (
    "calculations",
    "number-formats",
    "date-formats",
    "special-formats",
    "validation",
    "comb",
    "radio-groups",
    "many-pages",
    "signed",
    "xfa-static",
)
LEAST_PER_KIND = 2
MANY_PAGES = 10
COMB = 1 << 24
TIMEOUT_SECONDS = 120
MEMORY_LIMIT_BYTES = 2 << 30


def limit_child():
    resource.setrlimit(resource.RLIMIT_AS, (MEMORY_LIMIT_BYTES, MEMORY_LIMIT_BYTES))
    resource.setrlimit(resource.RLIMIT_CORE, (1, 1))


def qpdf(*args):
    result = subprocess.run(["qpdf", *args], stdout=subprocess.PIPE, stderr=subprocess.DEVNULL,
                            timeout=TIMEOUT_SECONDS, preexec_fn=limit_child, check=False)
    return result.stdout


def kinds_of(path):
    """The kinds of form feature the file at path exercises."""
    form = json.loads(qpdf("--json", "--json-key=acroform", "--json-key=pages", path))
    # Uncompressed, so scripts and dictionaries can be searched as text.
    text = qpdf("--qdf", "--object-streams=disable", path, "-").decode("latin-1")
    fields = form["acroform"]["fields"]
    found = {
        "calculations": re.search(r"/CO\s*\[", text) and re.search(r"/C\s*(<<|\d+ 0 R)", text),
        "number-formats": "AFNumber_Format" in text,
        "date-formats": "AFDate_Format" in text,
        "special-formats": "AFSpecial_Format" in text,
        "validation": re.search(r"/V\s*<<\s*/(JS|S\s*/JavaScript)|AFRange_Validate|/AA\s*<<[^>]*?/V\s+\d+ 0 R", text),
        "comb": any(f.get("fieldtype") == "/Tx" and f.get("fieldflags", 0) & COMB for f in fields),
        "radio-groups": len({f["fullname"] for f in fields if f.get("isradiobutton")}) >= 2,
        "many-pages": len(form["pages"]) >= MANY_PAGES,
        "signed": any(f.get("fieldtype") == "/Sig" for f in fields) and re.search(r"/ByteRange\s*\[", text),
        # A static XFA form draws its pages from the AcroForm fields; a dynamic one needs an XFA renderer.
        "xfa-static": "/XFA" in text and "/NeedsRendering true" not in text,
    }
    return {kind for kind, present in found.items() if present}


def main():
    with open(os.path.join(HERE, "sources.json"), encoding="utf-8") as f:
        files = next(s for s in json.load(f)["sets"] if s["name"] == SET)["files"]
    root = os.path.join(corpus_dir(), SET)
    problems = []
    counts = dict.fromkeys(KINDS, 0)
    for entry in files:
        listed = set(entry["exercises"])
        unknown = listed - set(KINDS)
        if unknown:
            problems.append(f"{entry['path']}: unknown kinds {sorted(unknown)}")
        found = kinds_of(os.path.join(root, entry["path"]))
        if found != listed:
            problems.append(f"{entry['path']}: lists {sorted(listed)}, has {sorted(found)}")
        for kind in found:
            counts[kind] += 1
    problems.extend(f"only {n} forms exercise {kind}; at least {LEAST_PER_KIND} must"
                    for kind, n in counts.items() if n < LEAST_PER_KIND)
    if problems:
        print("FAIL  real forms in the corpus:")
        for problem in problems:
            print(f"  {problem}")
        return 1
    print(f"OK    {len(files)} real forms: " + ", ".join(f"{n} {kind}" for kind, n in counts.items()))
    return 0


if __name__ == "__main__":
    sys.exit(main())
