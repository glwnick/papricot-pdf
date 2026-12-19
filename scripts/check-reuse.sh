#!/usr/bin/env bash
# SPDX-FileCopyrightText: 2026 The Papricot Authors
# SPDX-License-Identifier: AGPL-3.0-or-later
# Checks that every file the project authors states its copyright and license (REUSE specification).
#
# The check runs on a hard-linked copy of the files git would commit (tracked, or new and not ignored), without vendored
# MuPDF, so build outputs and machine-local files never reach it.
# Vendored MuPDF (third_party/mupdf) is excluded: it keeps upstream's own license files, and the licenses of the
# components built into the app are listed in app/third-party.toml and checked against the build
# (docs/adr/0030-settings-about-licenses.md).
set -euo pipefail
cd "$(dirname "$0")/.."

if ! command -v reuse >/dev/null; then
  echo "reuse is not installed: sudo apt install reuse" >&2
  exit 1
fi

tree="build/reuse-check/tree"
rm -rf "$tree"
mkdir -p "$tree"
trap 'rm -rf "$tree"' EXIT
# The index still lists a tracked file deleted but not yet staged; it has nothing to check, so rsync skips it.
git ls-files -z --cached --others --exclude-standard -- . ':!third_party/mupdf' |
  rsync -a --link-dest="$PWD" --from0 --ignore-missing-args --files-from=- ./ "$tree/"
# Git must not find the repository above the copy: reuse would check that instead, vendored MuPDF included.
(cd "$tree" && GIT_CEILING_DIRECTORIES="$(dirname "$(pwd -P)")" reuse lint)
