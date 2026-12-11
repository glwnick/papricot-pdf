#!/usr/bin/env bash
# SPDX-FileCopyrightText: 2026 The Papricot Authors
# SPDX-License-Identifier: AGPL-3.0-or-later
#
# Runs a command in its own memory-limited systemd scope, so heavy work (emulators, Gradle, the reproducible build)
# slows down under memory pressure instead of pushing the whole session into the system's out-of-memory guard,
# which once closed the terminal or app that started it.
# Usage: scripts/contained.sh NAME MEMORY_HIGH COMMAND [ARGS...]
#   scripts/contained.sh emulators 9G scripts/start-emulators.sh
#   scripts/contained.sh gates 12G scripts/check-all.sh --device
# Without systemd (or outside a user session) the command simply runs as it is.
set -euo pipefail
[ $# -ge 3 ] || { echo "usage: $0 NAME MEMORY_HIGH COMMAND [ARGS...]" >&2; exit 2; }
name="$1"
memory_high="$2"
shift 2
if command -v systemd-run >/dev/null && systemd-run --user --scope --quiet --collect true >/dev/null 2>&1; then
  exec systemd-run --user --scope --quiet --collect --unit="papricot-$name-$$" -p MemoryHigh="$memory_high" -- "$@"
fi
echo "contained.sh: systemd user session not available; running without a memory limit" >&2
exec "$@"
