#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 The Papricot Authors
# SPDX-License-Identifier: AGPL-3.0-or-later
"""Makes the fonts the app writes text with (docs/adr/0078-fonts-for-added-text.md) in core/fonts/src/main/assets/fonts.

They are Noto Sans, Noto Serif and Noto Sans Mono, downloaded from the project's own repository at a fixed commit, checked
against the sha256 below, and cut to the Latin, Greek and Cyrillic letters, marks, punctuation, currencies and common signs:
for every other script Android has fonts of its own. Hinting goes, as nothing here draws by it, and so do ligatures, as
nobody who edits text wants two letters stuck together; accents and kerning stay.

Needs fontTools 4.61.1: another version may write other bytes.

Usage:
  make_fonts.py          make the fonts
  make_fonts.py --check  make them elsewhere and compare them with those in the source tree
"""

import hashlib
import io
import os
import sys
import urllib.request

import fontTools
from fontTools import subset

FONTTOOLS = "4.61.1"
COMMIT = "fd17544827d0f0b9bb0c4c062f157bc2b324eea2"
URL = "https://raw.githubusercontent.com/notofonts/notofonts.github.io/{commit}/fonts/{family}/googlefonts/ttf/{name}"
SHA256 = {
    "NotoSans-Bold.ttf": "53b53721b1910c7e058c4f012126b41273d493b04d69c1ac50924f7eff8e8039",
    "NotoSans-BoldItalic.ttf": "fe7f2312594209a05a5f14df953466d2c5ad1a0d7e7cbdbef96e8c737c6b45c1",
    "NotoSans-Italic.ttf": "88bcfc71e6c256acbad8bd9d539878b6e43dff35b488c9cae96cac6b7bcc20ac",
    "NotoSans-Regular.ttf": "97eaf07030b89da4eceace86b12f4d7debb3cb212082c3938803eac7111221c9",
    "NotoSansMono-Bold.ttf": "4d063be01a00694bf7183d6799d5611760121dcfd526f8b07280ba79115ce02a",
    "NotoSansMono-Regular.ttf": "74fd536351d0f30a73410e1bd223a0ebf763dd4808eb844aa2aed18c0d6e3c84",
    "NotoSerif-Bold.ttf": "c2995523c6c74add1a70e6e3a5622957b6431ccd337995bb20fce29ec4286d31",
    "NotoSerif-BoldItalic.ttf": "0750c9f53910b4a3454e6a255271f2688e1631bd9063d5da35d44e17ecb0400c",
    "NotoSerif-Italic.ttf": "99f29a6112d424d034e05f92f4b80b462ed8e7b7bc81f62569e68c756642f0b2",
    "NotoSerif-Regular.ttf": "f182e1245d978506e7c64c048f992e7d2dfe5ca8bc851af55ad66da0b2214f7c",
}
LETTERS = ",".join((
    "U+0020-007E,U+00A0-024F,U+0259,U+1E00-1EFF",  # Latin, with Vietnamese and every European language
    "U+02B0-02FF,U+0300-036F,U+25CC",  # letters and marks that change others
    "U+0370-03FF,U+1F00-1FFF",  # Greek, ancient too
    "U+0400-052F",  # Cyrillic
    "U+2000-206F,U+2070-209F,U+20A0-20C0",  # punctuation, small digits, currencies
    "U+2100-214F,U+2150-215F,U+2190-2199",  # letterlike signs, fractions, arrows
    "U+2212,U+2215,U+221A,U+221E,U+2248,U+2260,U+2264-2265,U+FFFD",  # signs of arithmetic, and the one for a missing letter
))
ASSETS = os.path.join(os.path.dirname(os.path.abspath(__file__)), "../../core/fonts/src/main/assets/fonts")


def download(name):
    family = name.split("-")[0]
    with urllib.request.urlopen(URL.format(commit=COMMIT, family=family, name=name), timeout=60) as reply:
        font = reply.read()
    if hashlib.sha256(font).hexdigest() != SHA256[name]:
        sys.exit(f"{name} is not the font expected")
    return font


def cut(font):
    options = subset.Options()
    options.layout_features = ["kern", "mark", "mkmk", "ccmp", "locl"]
    options.hinting = False
    options.glyph_names = False
    options.notdef_outline = True
    options.recalc_timestamp = False
    # The names, the copyright and the license go with the font, as its license asks.
    options.name_IDs = [0, 1, 2, 3, 4, 5, 6, 13, 14]
    opened = subset.load_font(io.BytesIO(font), options)
    subsetter = subset.Subsetter(options)
    subsetter.populate(unicodes=subset.parse_unicodes(LETTERS))
    subsetter.subset(opened)
    out = io.BytesIO()
    subset.save_font(opened, out, options)
    return out.getvalue()


def main():
    if fontTools.version != FONTTOOLS:
        sys.exit(f"fontTools {FONTTOOLS} is needed, not {fontTools.version}")
    check = sys.argv[1:] == ["--check"]
    if sys.argv[1:] and not check:
        sys.exit(__doc__)
    os.makedirs(ASSETS, exist_ok=True)
    for name in SHA256:
        made = cut(download(name))
        path = os.path.join(ASSETS, name)
        if check:
            with open(path, "rb") as f:
                if f.read() != made:
                    sys.exit(f"{name} in the source tree is another one")
        else:
            with open(path, "wb") as f:
                f.write(made)
        print(f"{name}: {len(made)} bytes")


if __name__ == "__main__":
    main()
