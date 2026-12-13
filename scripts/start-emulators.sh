#!/usr/bin/env bash
# SPDX-FileCopyrightText: 2026 The Papricot Authors
# SPDX-License-Identifier: AGPL-3.0-or-later
#
# Boots the test emulators headless, each in its own memory-limited scope (scripts/contained.sh), and waits until
# they are ready. Already running emulators are left alone. They render with the host's GPU (decided
# 2026-11-29), not SwiftShader's software rendering, which made device runs slow and decided frame timing.
# Usage: scripts/start-emulators.sh [AVD...]   (default: the two that hold the benchmark baselines)
set -euo pipefail
cd "$(dirname "$0")/.."
export ANDROID_HOME="${ANDROID_HOME:-$HOME/Android/Sdk}"
adb="$ANDROID_HOME/platform-tools/adb"
GESTURAL=com.android.internal.systemui.navbar.gestural
avds=("$@")
[ ${#avds[@]} -gt 0 ] || avds=(ol_phone_api37 ol_lowend_api28)
log_dir="${TMPDIR:-/tmp}/papricot-emulators"
mkdir -p "$log_dir"

running_avds() {
  local serial
  for serial in $("$adb" devices | awk '/^emulator-/{print $1}'); do
    "$adb" -s "$serial" emu avd name 2>/dev/null | head -1 | tr -d '\r'
  done
}

for avd in "${avds[@]}"; do
  if grep -qx "$avd" <<<"$(running_avds)"; then
    echo "$avd is already running"
    continue
  fi
  # Measured: an emulator uses about twice its guest RAM (2 GB guest: 4 GB), plus file cache. The limit leaves room
  # for that, so normal use is never throttled (which would distort benchmarks), but caps a runaway.
  ram_mb=$(sed -nE 's/^hw\.ramSize *= *([0-9]+).*/\1/p' "$HOME/.android/avd/$avd.avd/config.ini")
  limit="$(( ${ram_mb:-2048} * 3 / 2 / 1024 + 3 ))G"
  # Always a full boot (-no-snapshot), never the saved state of an earlier session: the gate stops the emulators after
  # the device tests and starts them again to benchmark on fresh ones, but the quick-boot snapshot brought the worn
  # session back, and the Android 9 emulator then grew to 8 GB within minutes and measured far too slow (2026-12-03).
  echo "Starting $avd (memory limit $limit)"
  scripts/contained.sh "emulator-$avd" "$limit" \
    nohup "$ANDROID_HOME/emulator/emulator" -avd "$avd" -no-snapshot -no-window -no-audio -no-boot-anim -gpu host \
    >"$log_dir/$avd.log" 2>&1 &
done

echo "Waiting for ${#avds[@]} emulator(s) to finish booting"
for _ in $(seq 1 120); do
  ready=0
  for serial in $("$adb" devices | awk '/^emulator-.*device$/{print $1}'); do
    name=$("$adb" -s "$serial" emu avd name 2>/dev/null | head -1 | tr -d '\r')
    booted=$("$adb" -s "$serial" shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')
    for avd in "${avds[@]}"; do
      [ "$name" = "$avd" ] && [ "$booted" = 1 ] && ready=$((ready + 1))
    done
  done
  if [ "$ready" -eq "${#avds[@]}" ]; then
    # Gesture navigation, as on today's phones, wherever the system has it (Android 10 and later): the navigation bar
    # is then a slim strip under the app, where nothing of the app's may be left that cannot be used.
    for serial in $("$adb" devices | awk '/^emulator-.*device$/{print $1}'); do
      overlays=$("$adb" -s "$serial" shell cmd overlay list 2>/dev/null | tr -d '\r')
      if grep -F "$GESTURAL" <<<"$overlays" >/dev/null; then
        "$adb" -s "$serial" shell cmd overlay enable-exclusive --category "$GESTURAL"
      fi
    done
    echo "Ready: ${avds[*]}"
    exit 0
  fi
  sleep 5
done
echo "Emulators did not finish booting within 10 minutes; see $log_dir" >&2
exit 1
