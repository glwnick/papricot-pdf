#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 The Papricot Authors
# SPDX-License-Identifier: AGPL-3.0-or-later
"""Writes smoke-damaged.pdf, the engine contract's damaged document, from smoke.pdf.

The file says its cross-reference data is somewhere it is not, as in a file that was changed on its way (line endings
converted, for example). Everything else is as in smoke.pdf, so an engine that repairs it must find the same content.

    cd core/testing/src/main/assets/papricot-fixtures
    python3 -I ../../../../../../tools/fixtures/make_damaged.py smoke.pdf smoke-damaged.pdf
"""

import re
import sys
from pathlib import Path


def main():
    if len(sys.argv) != 3:
        sys.exit(__doc__)
    original = Path(sys.argv[1]).read_bytes()
    damaged, replaced = re.subn(rb"startxref\n\d+\n", b"startxref\n17\n", original)
    if replaced != 1:
        sys.exit("expected exactly one startxref in %s, found %d" % (sys.argv[1], replaced))
    Path(sys.argv[2]).write_bytes(damaged)


if __name__ == "__main__":
    main()
