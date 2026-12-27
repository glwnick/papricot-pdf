#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 The Papricot Authors
# SPDX-License-Identifier: AGPL-3.0-or-later
"""Makes core/testing/src/main/assets/papricot-fixtures/variable.otf: a font of two letters, A and B, whose weight can be
chosen, with its outlines in the CFF2 format, which PDF does not know (docs/adr/0078-fonts-for-added-text.md).

Needs fontTools 4.61.1.

Usage: make_variable_font.py
"""

import os

from fontTools.fontBuilder import FontBuilder
from fontTools.misc.psCharStrings import T2CharString

TARGET = os.path.join(os.path.dirname(os.path.abspath(__file__)),
                      "../../core/testing/src/main/assets/papricot-fixtures/variable.otf")
# Regular and bold: the bar of each letter is 100 units wide, and 200 at the other end of the axis.
BAR = [100, 0, "rmoveto", 100, 100, 1, "blend", "hlineto", 700, "vlineto", -100, -100, 1, "blend", "hlineto"]


def main():
    glyphs = [".notdef", "A", "B"]
    font = FontBuilder(1000, isTTF=False)
    font.setupGlyphOrder(glyphs)
    font.setupCharacterMap({ord("A"): "A", ord("B"): "B"})
    font.setupNameTable({"familyName": "Papricot Variable", "styleName": "Regular", "psName": "PapricotVariable-Regular"})
    font.setupFvar([("wght", 400, 400, 700, "Weight")], [])
    letters = {name: T2CharString(program=list(BAR)) for name in glyphs}
    font.setupCFF2(letters, regions=[{"wght": (0, 1, 1)}])
    font.setupHorizontalMetrics({name: (400, 100) for name in glyphs})
    font.setupHorizontalHeader(ascent=800, descent=-200)
    font.setupOS2(sTypoAscender=800, sTypoDescender=-200, usWeightClass=400)
    font.setupPost()
    font.font["head"].created = font.font["head"].modified = 0
    font.font.recalcTimestamp = False
    font.save(TARGET)


if __name__ == "__main__":
    main()
