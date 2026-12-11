#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 The Papricot Authors
# SPDX-License-Identifier: AGPL-3.0-or-later
"""Fails if an APK contains code that matches a known tracker signature.

Signatures come from the Exodus Privacy tracker list stored in tools/trackers/exodus-trackers.json (see the README
there). Like Exodus, every class defined in the APK's dex files is matched against each tracker's code signature,
a regular expression over dotted class names.

Usage:
  check-trackers.py APK...       scan APKs; exit 1 if any tracker is found
  check-trackers.py --self-test  build a tiny APK with a planted tracker class and make sure it is caught
"""

import json
import os
import re
import shutil
import struct
import subprocess
import sys
import tempfile
import zipfile

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
TRACKERS = os.path.join(ROOT, "tools", "trackers", "exodus-trackers.json")


def load_signatures():
    with open(TRACKERS, encoding="utf-8") as f:
        trackers = json.load(f)["trackers"].values()
    return [(t["name"], re.compile(t["code_signature"])) for t in trackers if t.get("code_signature")]


def uleb128(data, offset):
    result, shift = 0, 0
    while True:
        byte = data[offset]
        offset += 1
        result |= (byte & 0x7F) << shift
        if byte < 0x80:
            return result, offset
        shift += 7


def defined_classes(dex):
    """Dotted names of the classes a dex file defines (class_defs -> type_ids -> string_ids)."""
    if dex[:4] != b"dex\n":
        raise ValueError("not a dex file")
    string_ids_off, = struct.unpack_from("<I", dex, 0x3C)
    type_ids_off, = struct.unpack_from("<I", dex, 0x44)
    class_defs_size, class_defs_off = struct.unpack_from("<II", dex, 0x60)
    names = []
    for i in range(class_defs_size):
        type_idx, = struct.unpack_from("<I", dex, class_defs_off + 32 * i)
        string_idx, = struct.unpack_from("<I", dex, type_ids_off + 4 * type_idx)
        data_off, = struct.unpack_from("<I", dex, string_ids_off + 4 * string_idx)
        length, start = uleb128(dex, data_off)
        end = dex.index(b"\x00", start)
        descriptor = dex[start:end].decode("utf-8", errors="replace")
        if descriptor.startswith("L") and descriptor.endswith(";"):
            names.append(descriptor[1:-1].replace("/", "."))
    return names


def apk_classes(path):
    with zipfile.ZipFile(path) as apk:
        dex_names = sorted(n for n in apk.namelist() if re.fullmatch(r"classes\d*\.dex", n))
        if not dex_names:
            raise ValueError(f"{path} contains no dex files")
        classes = []
        for name in dex_names:
            classes.extend(defined_classes(apk.read(name)))
    return classes


def scan(path, signatures):
    classes = apk_classes(path)
    found = {}
    for tracker, signature in signatures:
        hits = [c for c in classes if signature.search(c)]
        if hits:
            found[tracker] = hits
    return classes, found


def self_test(signatures):
    """Compiles com.appsflyer.Planted, converts it with d8 and checks that the scan reports AppsFlyer."""
    sdk = os.environ.get("ANDROID_HOME", os.path.expanduser("~/Android/Sdk"))
    d8 = os.path.join(sdk, "cmdline-tools", "latest", "bin", "d8")
    work = tempfile.mkdtemp(prefix="tracker-self-test-")
    try:
        source_dir = os.path.join(work, "com", "appsflyer")
        os.makedirs(source_dir)
        with open(os.path.join(source_dir, "Planted.java"), "w", encoding="utf-8") as f:
            f.write("package com.appsflyer; public class Planted {}\n")
        subprocess.run(["javac", "--release", "17", "-d", work, os.path.join(source_dir, "Planted.java")], check=True)
        subprocess.run([d8, "--output", work, os.path.join(source_dir, "Planted.class")], check=True,
                       stdout=subprocess.DEVNULL)
        apk = os.path.join(work, "planted.apk")
        with zipfile.ZipFile(apk, "w") as z:
            z.write(os.path.join(work, "classes.dex"), "classes.dex")
        classes, found = scan(apk, signatures)
        if classes != ["com.appsflyer.Planted"] or not any("AppsFlyer" in name for name in found):
            print(f"FAIL  self-test: planted tracker not detected (classes={classes}, found={list(found)})")
            return 1
        print(f"OK    self-test: planted com.appsflyer class detected as {', '.join(found)}")
        return 0
    finally:
        shutil.rmtree(work)


def main(args):
    signatures = load_signatures()
    if args == ["--self-test"]:
        return self_test(signatures)
    if not args:
        print(__doc__)
        return 2
    failed = False
    for path in args:
        classes, found = scan(path, signatures)
        if found:
            failed = True
            for tracker, hits in sorted(found.items()):
                print(f"FAIL  {os.path.relpath(path, ROOT)}: {tracker} ({len(hits)} classes, e.g. {hits[0]})")
        else:
            print(f"OK    {os.path.relpath(path, ROOT)}: {len(classes)} classes, none match {len(signatures)} tracker signatures")
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
