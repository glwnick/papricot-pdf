#!/usr/bin/env bash
# SPDX-FileCopyrightText: 2026 The Papricot Authors
# SPDX-License-Identifier: AGPL-3.0-or-later
# Copies the verified test corpus and its expectations to every connected device for CorpusEngineTest.
# Only changed files are transferred, so repeated runs are quick.
set -euo pipefail
cd "$(dirname "$0")/../.."
export ANDROID_HOME="${ANDROID_HOME:-$HOME/Android/Sdk}"
adb="$ANDROID_HOME/platform-tools/adb"
corpus="${PAPRICOT_CORPUS:-$HOME/papricot-corpus}"
target="/data/local/tmp/papricot-corpus"

python3 -I tools/corpus/fetch.py --verify
if [ ! -f "$corpus/expectations.json" ] || [ tools/corpus/manifest.json -nt "$corpus/expectations.json" ] \
  || [ tools/corpus/expectations.py -nt "$corpus/expectations.json" ]; then
  python3 -I tools/corpus/expectations.py
fi

mapfile -t devices < <("$adb" devices | awk 'NR > 1 && $2 == "device" { print $1 }')
if [ "${#devices[@]}" -eq 0 ]; then
  echo "No device or emulator connected." >&2
  exit 1
fi
for device in "${devices[@]}"; do
  "$adb" -s "$device" shell mkdir -p "$target"
  "$adb" -s "$device" push --sync "$corpus/." "$target/" | tail -1
  # The test app reads the files directly, so they must be readable by other users on the device.
  "$adb" -s "$device" shell chmod -R a+rX "$target"
  echo "OK    corpus on $device"
done
