#!/usr/bin/env bash
# SPDX-FileCopyrightText: 2026 The Papricot Authors
# SPDX-License-Identifier: AGPL-3.0-or-later
# Verifies that vendored third-party code is unmodified, by comparing a tree hash with third_party/README.md.
# Usage:
#   scripts/verify-vendored.sh            check
#   scripts/verify-vendored.sh --update   print the current hash to record after an intentional update
set -euo pipefail
cd "$(dirname "$0")/.."

tree_hash() {
  (cd "$1" && find . -type f -print0 | LC_ALL=C sort -z | xargs -0 sha256sum | sha256sum | cut -d' ' -f1)
}

actual=$(tree_hash third_party/mupdf)
if [ "${1:-}" = "--update" ]; then
  echo "$actual"
  exit 0
fi

expected=$(grep -m1 '^| Tree hash |' third_party/README.md | grep -oE '[0-9a-f]{64}')
if [ "$actual" = "$expected" ]; then
  echo "third_party/mupdf matches the recorded tree hash."
else
  echo "third_party/mupdf has been modified (expected $expected, got $actual)." >&2
  echo "Vendored code must stay unmodified; see third_party/README.md." >&2
  exit 1
fi
