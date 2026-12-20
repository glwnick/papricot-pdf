#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 The Papricot Authors
# SPDX-License-Identifier: AGPL-3.0-or-later
"""Asks qpdf, an independent PDF implementation, what every corpus file should be, and writes expectations.json
into the corpus directory for the device corpus test.

Each file gets a kind:
  valid     qpdf finds no problem and no password is needed; the engine must open it with the same page count
  password  a password is required; the engine must ask for it
  warnings  qpdf repaired problems; the engine must not crash or hang, and page counts are reported if they differ
  broken    qpdf reports errors; the engine must not crash or hang

A valid file with a form, or one with warnings (many real forms have only stale linearization hints), also gets
"widgets": the shown form widgets qpdf finds on each of its first pages, which the engine must report alike.
"""

import concurrent.futures
import json
import os
import resource
import subprocess
import sys

# Importing a sibling script must not leave a bytecode cache in the source tree.
sys.dont_write_bytecode = True
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from fetch import corpus_dir  # noqa: E402

TIMEOUT_SECONDS = 60
# Some test files are built to exhaust memory; one qpdf may use at most this much, so a run never takes the machine down.
MEMORY_LIMIT_BYTES = 1 << 30
WORKERS = max(1, (os.cpu_count() or 2) // 2)
# The pages whose form widgets are counted: as many as CorpusEngineTest reads (ANNOTATED_PAGES).
FORM_PAGES = 10
# Widgets with these annotation flags are never shown, and the engine does not report them.
HIDDEN = 1 << 1
NO_VIEW = 1 << 5


def limit_child():
    """Runs in each qpdf process before it starts."""
    resource.setrlimit(resource.RLIMIT_AS, (MEMORY_LIMIT_BYTES, MEMORY_LIMIT_BYTES))
    # Some test files crash qpdf itself. A core limit of exactly 1 tells the kernel not to hand the crash to the
    # system crash reporter (apport on Ubuntu), so a corpus run never opens crash dialogs or leaves reports behind.
    resource.setrlimit(resource.RLIMIT_CORE, (1, 1))


def qpdf(*args):
    try:
        result = subprocess.run(
            ["qpdf", *args],
            stdout=subprocess.PIPE,
            # Warnings can be long and are not always UTF-8; only exit codes and stdout matter here.
            stderr=subprocess.DEVNULL,
            text=True,
            errors="replace",
            timeout=TIMEOUT_SECONDS,
            preexec_fn=limit_child,
        )
        return result.returncode, result.stdout.strip()
    except subprocess.TimeoutExpired:
        return None, ""


def classify(path):
    needs_password, _ = qpdf("--requires-password", path)
    if needs_password == 0:
        return {"kind": "password"}
    if needs_password is not None and needs_password < 0:
        # qpdf itself crashed on the file (negative exit code is the signal).
        return {"kind": "broken", "qpdf": f"crashed with signal {-needs_password}"}
    check, _ = qpdf("--check", path)
    if check is not None and check < 0:
        return {"kind": "broken", "qpdf": f"crashed with signal {-check}"}
    pages_code, pages = qpdf("--show-npages", path)
    page_count = int(pages) if pages_code == 0 and pages.isdigit() else None
    if check == 0 and page_count:
        return {"kind": "valid", "pages": page_count, **widgets(path, page_count)}
    if check == 3:
        return {"kind": "warnings", "pages": page_count, **(widgets(path, page_count) if page_count else {})}
    return {"kind": "broken"}


def widgets(path, page_count):
    """The number of shown form widgets on each of the first FORM_PAGES pages, if the file has a form."""
    code, output = qpdf("--json", "--json-key=acroform", path)
    if code != 0:
        return {}
    form = json.loads(output)["acroform"]
    if not form["fields"]:
        return {}
    counts = [0] * min(page_count, FORM_PAGES)
    for field in form["fields"]:
        page = field["pageposfrom1"]
        if 1 <= page <= len(counts) and not field["annotation"]["annotationflags"] & (HIDDEN | NO_VIEW):
            counts[page - 1] += 1
    return {"widgets": counts}


def main():
    root = corpus_dir()
    paths = sorted(
        os.path.relpath(os.path.join(directory, name), root)
        for directory, _, names in os.walk(root)
        for name in names
        if name.lower().endswith(".pdf")
    )
    if not paths:
        sys.exit(f"No PDFs under {root}; run tools/corpus/fetch.py first.")
    with concurrent.futures.ThreadPoolExecutor(max_workers=WORKERS) as pool:
        results = dict(zip(paths, pool.map(lambda p: classify(os.path.join(root, p)), paths)))
    with open(os.path.join(root, "expectations.json"), "w", encoding="utf-8") as f:
        json.dump({"generator": "qpdf", "files": results}, f, indent=1, sort_keys=True)
        f.write("\n")
    kinds = {}
    for result in results.values():
        kinds[result["kind"]] = kinds.get(result["kind"], 0) + 1
    print(f"OK    expectations for {len(results)} files: " + ", ".join(f"{n} {k}" for k, n in sorted(kinds.items())))


if __name__ == "__main__":
    main()
