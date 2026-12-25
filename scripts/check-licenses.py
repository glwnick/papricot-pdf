#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 The Papricot Authors
# SPDX-License-Identifier: AGPL-3.0-or-later
"""Fails if the app holds code or files that the third-party list (app/third-party.toml) does not name.

The build checks the list's Maven libraries itself (ThirdPartyLicensesTask); this script checks the rest
(docs/adr/0030-settings-about-licenses.md):

- native: every compile unit linked into MuPDF's native library in the release build, read from its debug information
  (the unstripped library Gradle merges before packaging), comes from a folder some entry names, or is a file outside
  MuPDF whose copyright header names the project alone, and every folder an entry names is linked in;
- prebuilt: every other native library in the release build, which comes built inside a Maven library, is named by an
  entry, and every one named is there;
- files: every file in a main source set whose SPDX header names another copyright holder than the project's lies
  under a path some entry names; what a binary file, such as a font, cannot say itself, REUSE.toml says for it;
- MuPDF's version in the list is the vendored one.

Usage:
  check-licenses.py              check the release build (run after ./gradlew build)
  check-licenses.py --self-test  check the matching rules on made-up compile units and files
"""

import glob
import os
import re
import subprocess
import sys
import tomllib

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
LIST = os.path.join(ROOT, "app", "third-party.toml")
MUPDF = "third_party/mupdf/"
NATIVE_LIBS = "app/build/intermediates/merged_native_libs/release/mergeReleaseNativeLibs/out/lib"
BUILT_HERE = "libmupdf_java.so"
PROJECT_HOLDER = "The Papricot Authors"
UNKNOWN_HOLDER = "unknown (neither the file nor REUSE.toml says)"
SKIPPED_DIRS = {"build", ".gradle", ".git", ".kotlin", "third_party"}


def load():
    with open(LIST, "rb") as f:
        return tomllib.load(f)["component"]


def is_own(unit):
    """Whether [unit], a path relative to the repository, is a source file whose copyright header names the project alone."""
    try:
        with open(os.path.join(ROOT, unit), encoding="utf-8") as f:
            return is_own_header(f.read(2048))
    except (OSError, UnicodeDecodeError):
        return False


def is_own_header(head):
    holders = re.findall(r"SPDX-FileCopyrightText:\s*(.+)", head)
    return bool(holders) and all(PROJECT_HOLDER in holder for holder in holders)


def native_problems(components, units):
    """Problems with the list's native entries for the linked compile units (paths relative to the repository)."""
    keys = [(c["name"], key) for c in components for key in c.get("native", [])]
    problems = []
    for unit in units:
        if not unit.startswith(MUPDF):
            if is_own(unit):
                continue
            problems.append(f"Linked code from outside MuPDF that no entry names: {unit}")
            continue
        relative = unit[len(MUPDF):]
        if not any(relative.startswith(key) for _, key in keys):
            problems.append(f"Linked code that no entry names: {unit}")
    for name, key in keys:
        if not any(unit[len(MUPDF):].startswith(key) for unit in units if unit.startswith(MUPDF)):
            problems.append(f"\"{name}\" names native/{key}, which is not linked into the app")
    return problems


def prebuilt_problems(components, names):
    """Problems with the list's prebuilt entries for the native libraries not built here, by file name."""
    named = [(c["name"], key) for c in components for key in c.get("prebuilt", [])]
    problems = [f"Native library {n} that no entry names" for n in sorted(names) if n not in [k for _, k in named]]
    problems += [f"\"{name}\" names {key}, which the app does not hold" for name, key in named if key not in names]
    return problems


def file_problems(components, holders):
    """Problems for files ({path: holder}) whose holder is not the project's."""
    prefixes = [key for c in components for key in c.get("files", [])]
    problems = []
    for path, holder in sorted(holders.items()):
        if not any(path.startswith(p) for p in prefixes):
            problems.append(f"{path} is copyright {holder}, and no entry names it")
    for prefix in prefixes:
        if not any(path.startswith(prefix) for path in holders):
            problems.append(f"An entry names files/{prefix}, which holds no file of another copyright holder")
    return problems


def native_libraries():
    libraries = sorted(glob.glob(os.path.join(ROOT, NATIVE_LIBS, "*", "*.so")))
    if not libraries:
        sys.exit(f"No native libraries in {NATIVE_LIBS}: run ./gradlew build first")
    return libraries


def linked_units(libraries):
    sdk = os.environ.get("ANDROID_HOME", os.path.expanduser("~/Android/Sdk"))
    with open(os.path.join(ROOT, "gradle", "libs.versions.toml"), "rb") as f:
        ndk = tomllib.load(f)["versions"]["ndk"]
    dwarfdump = os.path.join(sdk, "ndk", ndk, "toolchains", "llvm", "prebuilt", "linux-x86_64", "bin", "llvm-dwarfdump")
    units = set()
    for library in (lib for lib in libraries if os.path.basename(lib) == BUILT_HERE):
        output = subprocess.run([dwarfdump, "--debug-info", library], check=True, capture_output=True, text=True).stdout
        names = re.findall(r'DW_TAG_compile_unit\n(?:.*\n)*?\s+DW_AT_name\s+\("([^"]+)"\)', output)
        if not names:
            sys.exit(f"No debug information in {library}: the check needs the unstripped library")
        units.update(names)
    return sorted(units)


def matches(pattern, path):
    """Whether [path] matches a REUSE.toml pattern, where * stays within a folder and ** does not."""
    parts = re.split(r"(\*\*/|\*\*|\*)", pattern)
    wild = {"**/": "(?:.*/)?", "**": ".*", "*": "[^/]*"}
    return re.fullmatch("".join(wild.get(part, re.escape(part)) for part in parts), path) is not None


def annotated_holders(annotations, path):
    """The copyright holders REUSE.toml's [annotations] give the file at [path]: those of the last one that matches it."""
    for annotation in reversed(annotations):
        patterns = annotation["path"]
        if any(matches(p, path) for p in ([patterns] if isinstance(patterns, str) else patterns)):
            named = annotation.get("SPDX-FileCopyrightText", [])
            return [named] if isinstance(named, str) else named
    return []


def other_holders():
    with open(os.path.join(ROOT, "REUSE.toml"), "rb") as f:
        annotations = tomllib.load(f)["annotations"]
    holders = {}
    for top, dirs, files in os.walk(ROOT):
        dirs[:] = [d for d in dirs if d not in SKIPPED_DIRS]
        relative_top = os.path.relpath(top, ROOT)
        if "/src/main" not in "/" + relative_top.replace(os.sep, "/") + "/":
            continue
        for name in files:
            path = os.path.join(top, name)
            relative = os.path.relpath(path, ROOT).replace(os.sep, "/")
            try:
                with open(path, encoding="utf-8") as f:
                    named = re.findall(r"SPDX-FileCopyrightText:\s*(.+)", f.read(2048))
            except UnicodeDecodeError:
                named = annotated_holders(annotations, relative) or [UNKNOWN_HOLDER]
            except OSError:
                continue
            for holder in named:
                if PROJECT_HOLDER not in holder:
                    holders[relative] = holder.strip()
    return holders


def version_problems(components):
    with open(os.path.join(ROOT, MUPDF, "include", "mupdf", "fitz", "version.h"), encoding="utf-8") as f:
        vendored = re.search(r'#define FZ_VERSION "([^"]+)"', f.read()).group(1)
    listed = next((c.get("version") for c in components if c["name"] == "MuPDF"), None)
    return [] if listed == vendored else [f"The list says MuPDF {listed}, the vendored MuPDF is {vendored}"]


def self_test():
    components = [
        {"name": "MuPDF", "native": ["source/"]},
        {"name": "Lib", "native": ["thirdparty/lib/"]},
        {"name": "Icons", "files": ["res/icons/"]},
    ]
    units = [MUPDF + "source/fitz/a.c", MUPDF + "thirdparty/lib/b.c"]
    assert native_problems(components, units) == []
    assert len(native_problems(components, units + [MUPDF + "thirdparty/new/c.c"])) == 1, "unnamed linked code"
    assert len(native_problems(components, units + ["elsewhere/d.c"])) == 1, "code from outside MuPDF"
    assert is_own_header(f"// SPDX-FileCopyrightText: 2026 {PROJECT_HOLDER}\n")
    assert not is_own_header("int x;\n"), "a file without a copyright header"
    assert not is_own_header("// SPDX-FileCopyrightText: 2020 Someone\n"), "a file of someone else's"
    both = f"// SPDX-FileCopyrightText: 2026 {PROJECT_HOLDER}\n// SPDX-FileCopyrightText: 2020 Someone\n"
    assert not is_own_header(both), "a file that is partly someone else's"
    assert len(native_problems(components, units[:1])) == 1, "an entry for code that is not linked"
    components.append({"name": "Graphics", "prebuilt": ["libgraphics.so"]})
    assert prebuilt_problems(components, {"libgraphics.so"}) == []
    assert len(prebuilt_problems(components, {"libgraphics.so", "libnew.so"})) == 1, "an unnamed prebuilt library"
    assert len(prebuilt_problems(components, set())) == 1, "an entry for a prebuilt library that is gone"
    assert file_problems(components, {"res/icons/a.xml": "Google LLC"}) == []
    assert len(file_problems(components, {"res/icons/a.xml": "Google LLC", "res/b.xml": "Someone"})) == 1
    assert len(file_problems(components, {})) == 1, "an entry for files that are gone"
    annotations = [
        {"path": ["**/*.png"], "SPDX-FileCopyrightText": f"2026 {PROJECT_HOLDER}"},
        {"path": "res/font/a.ttf", "SPDX-FileCopyrightText": "2014 Someone"},
        {"path": "res/theirs/*.png", "SPDX-FileCopyrightText": ["2015 Someone", "2016 Another"]},
    ]
    assert annotated_holders(annotations, "res/font/a.ttf") == ["2014 Someone"]
    assert annotated_holders(annotations, "a.png") == annotated_holders(annotations, "x/y/a.png") == [f"2026 {PROJECT_HOLDER}"]
    assert annotated_holders(annotations, "res/theirs/a.png") == ["2015 Someone", "2016 Another"], "the last one counts"
    assert annotated_holders(annotations, "res/theirs/in/a.png") == [f"2026 {PROJECT_HOLDER}"], "* stays within a folder"
    assert annotated_holders(annotations, "res/font/b.ttf") == [], "a binary file nothing is said of"
    print("Self-test passed: unnamed linked code, prebuilt libraries, files and stale entries are caught.")


def main():
    if sys.argv[1:] == ["--self-test"]:
        self_test()
        return
    components = load()
    libraries = native_libraries()
    units = linked_units(libraries)
    prebuilt = {os.path.basename(lib) for lib in libraries} - {BUILT_HERE}
    problems = (
        native_problems(components, units)
        + prebuilt_problems(components, prebuilt)
        + file_problems(components, other_holders())
        + version_problems(components)
    )
    if problems:
        print("The third-party list (app/third-party.toml) does not match the app:", file=sys.stderr)
        for problem in problems:
            print(f"  - {problem}", file=sys.stderr)
        sys.exit(1)
    print(f"Third-party list matches the app: {len(units)} linked compile units, {len(components)} entries.")


if __name__ == "__main__":
    main()
