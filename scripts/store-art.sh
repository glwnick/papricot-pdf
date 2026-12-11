#!/usr/bin/env bash
# SPDX-FileCopyrightText: 2026 The Papricot Authors
# SPDX-License-Identifier: AGPL-3.0-or-later
# Draws the Google Play listing's icon and feature graphic from their SVG sources in store/ (docs/STORE.md):
# store/icon_512.png (512 x 512) and store/feature_graphic.png (1024 x 500).
# It needs Inkscape, Pillow and the Noto Sans font, which the feature graphic's text is set in.
#
# Usage: scripts/store-art.sh
set -euo pipefail
cd "$(dirname "$0")/../store"
command -v inkscape >/dev/null || { echo "FAIL: Inkscape is not installed" >&2; exit 1; }
[ -n "$(fc-list 'Noto Sans:style=Bold' family)" ] || { echo "FAIL: the Noto Sans font is not installed" >&2; exit 1; }

# draw <name> <width> <height> <target> <mode>: <name>.svg as a PNG of that size; mode RGB drops transparency,
# which Google Play refuses in the feature graphic, RGBA keeps it.
draw() {
  inkscape "$1.svg" --export-type=png --export-filename="$1.tmp.png" --export-width="$2" --export-height="$3" >/dev/null 2>&1
  python3 -I - "$1.tmp.png" "$4" "$2" "$3" "$5" <<'PY'
import sys
from PIL import Image
source, target, width, height, mode = sys.argv[1], sys.argv[2], int(sys.argv[3]), int(sys.argv[4]), sys.argv[5]
picture = Image.open(source)
if picture.size != (width, height):
    raise SystemExit(f"{target}: drawn at {picture.size}, not {width} x {height}")
picture.convert(mode).save(target, optimize=True)
PY
  rm -f "$1.tmp.png"
  echo "store/$4"
}

draw icon 512 512 icon_512.png RGB
draw feature_graphic 1024 500 feature_graphic.png RGB
