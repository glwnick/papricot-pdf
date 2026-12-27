#!/usr/bin/env bash
# SPDX-FileCopyrightText: 2026 The Papricot Authors
# SPDX-License-Identifier: AGPL-3.0-or-later
# Takes the Google Play listing's screenshots (docs/STORE.md) on a running emulator, into store/screenshots/<kind>/,
# in the order of the captions:
#
#     scripts/store-shots.sh phone    on ol_phone_api37, at 1080 x 1920 (Google Play takes no picture more than twice
#                                     as tall as it is wide, and most phones' screens are)
#     scripts/store-shots.sh tablet   on ol_tablet_api37, at its own 2560 x 1600
#
# It writes the made-up documents of tools/store/make_demo_documents.py into Downloads, sets the emulator up for the
# pictures (light theme, a tidy status bar) and runs StoreScreenshots in :e2e, which opens them as a user would.
# It replaces the app's data and its own settings are put back at the end, so run it on an emulator only.
# Set ANDROID_SERIAL to pick the emulator when more than one runs.
set -euo pipefail
cd "$(dirname "$0")/.."
export ANDROID_HOME="${ANDROID_HOME:-$HOME/Android/Sdk}"
ADB="$ANDROID_HOME/platform-tools/adb"
KIND="${1:-}"
case "$KIND" in
  phone) SIZE=1080x1920 DENSITY=420 ;;
  tablet) SIZE="" DENSITY="" ;;
  *) echo "usage: scripts/store-shots.sh phone|tablet" >&2; exit 2 ;;
esac
OUT="store/screenshots/$KIND"
DOCUMENTS=build/store-documents
TEST_PACKAGE=eu.gn33.papricot.e2e
SHOTS=(1_home 2_annotate 3_organize 4_sign 5_redact 6_search 7_night 8_privacy)

fail() { echo "FAIL: $*" >&2; exit 1; }

"$ADB" get-state >/dev/null 2>&1 || fail "no device: start an emulator (scripts/start-emulators.sh), or set ANDROID_SERIAL"
[ "$("$ADB" shell getprop ro.kernel.qemu | tr -d '\r')" = 1 ] || fail "this is not an emulator, and the script replaces the app's data"

rm -rf "$DOCUMENTS"
python3 -I tools/store/make_demo_documents.py "$DOCUMENTS" >/dev/null
mapfile -t files < <(find "$DOCUMENTS" -name '*.pdf' -printf '%f\n' | sort)

demo() { "$ADB" shell am broadcast -a com.android.systemui.demo -e command "$@" >/dev/null; }
night="$("$ADB" shell cmd uimode night | tr -d '\r' | sed 's/.*: //')"
GESTURAL=com.android.internal.systemui.navbar.gestural
navigation="$("$ADB" shell cmd overlay list | tr -d '\r' | sed -n 's/^\[x\] \(com.android.internal.systemui.navbar.*\)/\1/p')"
restore() {
  demo exit || true
  if [ -n "$navigation" ]; then
    "$ADB" shell cmd overlay enable-exclusive --category "$navigation" || true
  else
    "$ADB" shell cmd overlay disable "$GESTURAL" || true
  fi
  "$ADB" shell wm size reset || true
  "$ADB" shell wm density reset || true
  "$ADB" shell cmd uimode night "$night" >/dev/null || true
  for name in "${files[@]}"; do "$ADB" shell rm -f "'/sdcard/Download/$name'" || true; done
}
trap restore EXIT

if [ -n "$SIZE" ]; then
  "$ADB" shell wm size "$SIZE"
  "$ADB" shell wm density "$DENSITY"
fi
"$ADB" shell cmd uimode night no >/dev/null
# Gesture navigation, the default on today's phones: a slim handle instead of buttons, and no taskbar of the
# emulator's own apps on a tablet.
"$ADB" shell cmd overlay enable-exclusive --category "$GESTURAL"
# A status bar without the emulator's own icons: a round time, full Wi-Fi and battery, no notifications.
"$ADB" shell settings put global sysui_demo_allowed 1
# The first demo mode after a boot shows the Wi-Fi icon twice on Android 17 (a demo one beside another);
# leaving it once and entering again shows it once.
demo enter
demo network -e wifi show -e level 4 -e fully true
sleep 1
demo exit
sleep 1
demo enter
demo clock -e hhmm 0900
demo battery -e level 100 -e plugged false
demo network -e wifi show -e level 4 -e fully true
# Only Wi-Fi: the emulator's mobile signal icon keeps its own color over a tinted bar.
demo network -e mobile hide
demo notifications -e visible false

for name in "${files[@]}"; do
  "$ADB" push "$DOCUMENTS/$name" "/sdcard/Download/$name" >/dev/null
  "$ADB" shell am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d "'file:///sdcard/Download/${name// /%20}'" >/dev/null
done

./gradlew --console=plain --quiet :app:installDebug :e2e:installDebug
result="$("$ADB" shell am instrument -w -e class "$TEST_PACKAGE.StoreScreenshots" -e storeShots true \
  "$TEST_PACKAGE/androidx.test.runner.AndroidJUnitRunner")"
if ! grep -q '^OK (1 test)' <<<"$result"; then
  mkdir -p build/store-shots
  "$ADB" exec-out run-as "$TEST_PACKAGE" cat files/store/failure.png >build/store-shots/failure.png || true
  fail "the screenshots were not taken (the screen then: build/store-shots/failure.png): $result"
fi

mkdir -p "$OUT"
rm -f "$OUT"/*.png
for shot in "${SHOTS[@]}"; do
  "$ADB" exec-out run-as "$TEST_PACKAGE" cat "files/store/$shot.png" >"$OUT/$shot.png"
  # Google Play takes no transparency in screenshots.
  python3 -I - "$OUT/$shot.png" <<'PY'
import sys
from PIL import Image
path = sys.argv[1]
picture = Image.open(path)
width, height = picture.size
if min(width, height) < 1080 or max(width, height) > 2 * min(width, height):
    raise SystemExit(f"{path}: {width} x {height} is not a size Google Play takes for its larger placements")
picture.convert("RGB").save(path, optimize=True)
PY
  echo "$OUT/$shot.png"
done
