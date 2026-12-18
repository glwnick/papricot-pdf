#!/usr/bin/env bash
# SPDX-FileCopyrightText: 2026 The Papricot Authors
# SPDX-License-Identifier: AGPL-3.0-or-later
#
# Runs the app's benchmarks (start, open, go to page, search, scroll, thumbnails, drawing ink, undo and redo, and
# scrolling past 10,000 annotations) on one real phone connected by
# USB, and checks them against the targets in benchmark/baselines.json: the jank target ("realDeviceTargets"), which
# only real hardware can measure, fails here; the others are reported (docs/adr/0007-benchmarks.md).
# The phone keeps no baselines: phones differ, so its results are compared with the targets alone.
#
# The benchmarks install the benchmark build (the release build signed with this computer's debug key) and clear the
# app's data before they start, so the app's recent files, places, bookmarks and settings on the phone are lost; the
# script installs the benchmark build again at the end, with nothing in it.
# Usage: scripts/phone-benchmarks.sh   (exactly one phone connected, unlocked, screen on, battery above 25%)
set -euo pipefail
cd "$(dirname "$0")/.."
export ANDROID_HOME="${ANDROID_HOME:-$HOME/Android/Sdk}"
adb="$ANDROID_HOME/platform-tools/adb"

mapfile -t phones < <("$adb" devices | awk 'NR > 1 && $2 == "device" && $1 !~ /^emulator-/ {print $1}')
if [ "${#phones[@]}" -ne 1 ]; then
  echo "FAIL  connect exactly one phone with USB debugging on (found ${#phones[@]})" >&2
  exit 1
fi
serial=${phones[0]}
export ANDROID_SERIAL=$serial

battery=$("$adb" shell dumpsys battery | awk -F': ' '/^ *level:/{print $2}' | tr -d '\r')
if [ -n "$battery" ] && [ "$battery" -le 25 ]; then
  echo "FAIL  the battery is at $battery%; charge it above 25% first (benchmarks refuse to measure a phone saving power)" >&2
  exit 1
fi
wakefulness=$("$adb" shell dumpsys power | awk -F= '/mWakefulness=/{print $2; exit}' | tr -d '\r')
keyguard=$("$adb" shell dumpsys window | awk -F= '/isKeyguardShowing=/{print $2; exit}' | tr -d '\r')
if [ "$wakefulness" != "Awake" ] || [ "$keyguard" = "true" ]; then
  echo "FAIL  the phone's screen is off or locked; unlock it and keep it on (the benchmarks cannot see the app behind the lock screen)" >&2
  exit 1
fi
model=$("$adb" shell getprop ro.product.model | tr -d '\r')
release=$("$adb" shell getprop ro.build.version.release | tr -d '\r')
echo "==> Benchmarks on $model (Android $release); about 30 minutes, keep the phone unlocked and leave it alone"
"$adb" shell svc power stayon usb > /dev/null || true

output=benchmark/startup/build/outputs/connected_android_test_additional_output
rm -rf "$output"
status=0
./gradlew --console=plain :benchmark:startup:connectedBenchmarkAndroidTest || status=$?
"$adb" shell svc power stayon false > /dev/null || true

echo "==> Installing the benchmark build again"
"$adb" install -r app/build/outputs/apk/benchmark/app-benchmark.apk > /dev/null

mapfile -t devices < <(find "$output" -name "*benchmarkData.json" -printf '%h\n' | xargs -r -d '\n' -n 1 basename | sort -u)
if [ "${#devices[@]}" -ne 1 ]; then
  echo "FAIL  no benchmark results from the phone (Gradle exit $status); the log above says why" >&2
  exit 1
fi
echo "==> Results for ${devices[0]}"
python3 -I scripts/check-benchmarks.py --device "${devices[0]}"
exit "$status"
