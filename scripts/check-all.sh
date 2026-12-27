#!/usr/bin/env bash
# SPDX-FileCopyrightText: 2026 The Papricot Authors
# SPDX-License-Identifier: AGPL-3.0-or-later
# Runs every quality gate. A task is only done when this passes.
# Usage:
#   scripts/check-all.sh            build, lint, detekt and ktlint rules, unit tests (including Konsist architecture
#                                   rules), permission allowlist, release build, dependency checksums, vendored-code
#                                   hash, native library alignment and hardening, third-party license list, tracker
#                                   scan, REUSE license headers, Google Play listing,
#                                   reproducible release build (two clean builds must match; about 4 minutes),
#                                   test corpus checksums, what its real forms exercise, and the round-trip validator's self-test
#                                   (the corpus and the other renderers must be fetched once:
#                                   python3 -I tools/corpus/fetch.py and python3 -I tools/interop/fetch.py)
#   scripts/check-all.sh --device   also run instrumented tests, including the corpus test, and the benchmarks on every
#                                   connected device/emulator (benchmark baselines need ol_phone_api37 and ol_lowend_api28)
set -euo pipefail
cd "$(dirname "$0")/.."
export ANDROID_HOME="${ANDROID_HOME:-$HOME/Android/Sdk}"
# An idle Gradle daemon keeps about 6 GB for hours, which the emulators need while they run.
trap './gradlew --stop --quiet >/dev/null 2>&1 || true' EXIT

run_device_tests=false
for arg in "$@"; do
  case "$arg" in
    --device) run_device_tests=true ;;
    *) echo "unknown option: $arg" >&2; exit 2 ;;
  esac
done

echo "==> Environment"
scripts/doctor.sh >/dev/null || { scripts/doctor.sh; exit 1; }

# The device steps install, test and restart every connected emulator, so only the project's own test emulators
# (scripts/create-avds.sh) may be connected: another one may belong to other work on this machine, which the gate must
# neither test on nor shut down. Checked first, so the build is not wasted.
if $run_device_tests; then
  others=()
  for serial in $(awk '/^emulator-.*device$/{print $1}' <<< "$("$ANDROID_HOME/platform-tools/adb" devices)"); do
    name="$("$ANDROID_HOME/platform-tools/adb" -s "$serial" emu avd name | head -1 | tr -d '\r')"
    [[ "$name" == ol_* ]] || others+=("$serial ($name)")
  done
  if [ "${#others[@]}" -gt 0 ]; then
    echo "Emulators that are not the project's test emulators are connected: ${others[*]}." >&2
    echo "Close them, or run the gate once they are done; it tests on and restarts every connected emulator." >&2
    exit 1
  fi
fi

echo "==> Build, lint (warnings are errors), detekt, unit and architecture tests, permission allowlist, release build"
# gradle/verification-metadata.xml makes every resolved dependency match its recorded SHA-256.
./gradlew --console=plain --warning-mode fail build

echo "==> Vendored code unmodified"
scripts/verify-vendored.sh

echo "==> Native libraries: 16 KB alignment and hardening"
shopt -s nullglob
artifacts=(app/build/outputs/apk/release/*.apk third_party/*/build/outputs/aar/*-release.aar)
for artifact in "${artifacts[@]}"; do
  scripts/check-native-libs.sh "$artifact"
done

echo "==> Third-party licenses: every linked native component, prebuilt library and third-party file is listed"
python3 -I scripts/check-licenses.py --self-test
python3 -I scripts/check-licenses.py

echo "==> Tracker scan (Exodus Privacy signatures)"
python3 -I scripts/check-trackers.py --self-test
python3 -I scripts/check-trackers.py app/build/outputs/apk/debug/*.apk app/build/outputs/apk/release/*.apk

echo "==> License headers (REUSE)"
scripts/check-reuse.sh

echo "==> Google Play listing: texts, pictures and privacy promises"
python3 -I scripts/check-store-listing.py --self-test
python3 -I scripts/check-store-listing.py

echo "==> Reproducible release build"
scripts/check-reproducible.sh

echo "==> Test corpus and round-trip validator"
python3 -I tools/corpus/fetch.py --verify
python3 -I tools/corpus/forms.py
python3 -I tools/interop/fetch.py --verify
python3 -I tools/corpus/roundtrip.py --self-test
python3 -I tools/corpus/check-compressed.py --self-test

if $run_device_tests; then
  adb="$ANDROID_HOME/platform-tools/adb"
  if ! grep -qE "\sdevice$" <<< "$("$adb" devices)"; then
    echo "No device or emulator connected; start one first (scripts/start-emulators.sh)." >&2
    exit 1
  fi
  # The emulators connected now must each report results for every module with instrumented tests: one that dies
  # during the run (the out-of-memory killer took one, 2026-11-30) would otherwise leave only the others' results.
  test_avds=()
  for serial in $(awk '/^emulator-.*device$/{print $1}' <<< "$("$adb" devices)"); do
    test_avds+=("$("$adb" -s "$serial" emu avd name | head -1 | tr -d '\r')")
  done
  echo "==> Test corpus on all connected devices"
  tools/corpus/push.sh

  echo "==> Instrumented tests on all connected devices (including the corpus test)"
  find . -path '*/build/outputs/androidTest-results' -prune -exec rm -rf {} + 2>/dev/null || true
  ./gradlew --console=plain connectedDebugAndroidTest

  # CorpusEngineTest saved every corpus file with one annotation added; each written file is validated here.
  echo "==> Saved corpus files on all connected devices (docs/adr/0036-saving.md)"
  python3 -I tools/corpus/check-saved.py

  # FillFormEndToEndTest filled in a real form through the app and saved it, CorpusFormsTest every form of the corpus, and
  # SignedFormTest a signed one; other readers must read and draw their values, and the signature must stay valid.
  echo "==> Filled forms on all connected devices (docs/adr/0050-fill-mode.md)"
  python3 -I tools/corpus/check-filled.py

  # CorpusFlattenFormsTest filled in and flattened every corpus form; every reader must draw it as before.
  echo "==> Flattened forms on all connected devices (docs/adr/0054-reset-flatten-xfa.md)"
  python3 -I tools/corpus/check-flattened.py

  # CorpusPagesTest moved, copied, turned, inserted and deleted pages of every corpus file; each page must be where it went.
  echo "==> Corpus files with changed pages on all connected devices (docs/adr/0064-page-changes.md)"
  python3 -I tools/corpus/check-pages.py

  # CorpusForeignPagesTest copied pages of every corpus file into a file, and from that into another document.
  echo "==> Copied corpus pages on all connected devices (docs/adr/0067-copying-pages-between-documents.md)"
  python3 -I tools/corpus/check-copied.py

  # OrganizePagesEndToEndTest moved, deleted and turned pages through the app's screens and saved them.
  echo "==> Pages organized in the app on all connected devices (docs/adr/0066-organizing-pages.md)"
  python3 -I tools/corpus/check-organized.py

  # SavePicturesEndToEndTest saved and shared pages as pictures; each must look as Poppler draws its page.
  echo "==> Pictures of pages on all connected devices (docs/adr/0072-pdf-to-pictures.md)"
  python3 -I tools/corpus/check-pictures.py

  # DocumentDetailsEndToEndTest changed what documents say of themselves; other readers must read it.
  echo "==> Details of documents on all connected devices (docs/adr/0073-tools-and-document-details.md)"
  python3 -I tools/corpus/check-details.py

  # CorpusProtectionTest gave the encrypted corpus files new passwords; other readers must open them with both, and only so.
  echo "==> Protected files on all connected devices (docs/adr/0074-password-protection.md)"
  python3 -I tools/corpus/check-protected.py

  # CorpusHiddenDataTest took hidden data out of corpus files; nothing of it may be left in them, used or not.
  echo "==> Files without hidden data on all connected devices (docs/adr/0075-removing-hidden-data.md)"
  python3 -I tools/corpus/check-sanitized.py

  # CorpusRedactionTest took out what lies under marks on corpus files, RedactionEndToEndTest through the app's screens; other programs must find nothing of it any more.
  echo "==> Redacted files on all connected devices (docs/adr/0080-redaction.md)"
  python3 -I tools/corpus/check-redacted.py

  # CorpusCompressionTest made corpus files smaller; other readers must find the same text in them and nearly the same looks.
  echo "==> Compressed files on all connected devices (docs/adr/0076-compressing.md)"
  python3 -I tools/corpus/check-compressed.py

  # CorpusTextMarkupTest saved files with text marked in each way; Poppler and Ghostscript must draw the marks alike.
  echo "==> Marked corpus files on all connected devices (docs/adr/0039-text-markup.md)"
  python3 -I tools/corpus/check-marked.py

  # InteropFilesTest saved one file per kind of annotation and option; every other reader must draw them as MuPDF does.
  echo "==> Annotations in other readers on all connected devices (docs/adr/0047-interoperability.md)"
  python3 -I tools/interop/check-interop.py

  # CorpusArchiveTest made every kind of change to files made for archives; veraPDF must find them valid still, but for what is explained.
  echo "==> PDF/A after changes on all connected devices (docs/adr/0081-pdf-a-after-changes.md)"
  python3 -I tools/interop/check-archive.py

  # CorpusFormScriptsTest filled in the corpus forms that calculate; pdf.js must calculate the same from the same values.
  echo "==> Calculated forms on all connected devices (docs/adr/0053-form-scripts.md)"
  python3 -I tools/interop/check-scripts.py

  # SignedFilesTest signed the fixtures and the corpus forms with signature fields, and SignFormEndToEndTest a form through
  # the app's screens; pdfsig and pyHanko must find each signature valid and of the kind it says it is, and Poppler,
  # Ghostscript, PDFium and pdf.js must draw the rest of each file as before it was signed.
  echo "==> Signed files on all connected devices (docs/adr/0059-digital-signing.md)"
  python3 -I tools/interop/check-signed.py

  # Benchmarks run the release code (the app's benchmark build and release-built engine tests), so they also
  # prove that R8 keeps everything the release build needs. Stale results must never be compared.
  echo "==> Benchmarks on all connected devices (docs/adr/0007-benchmarks.md)"
  # Benchmarks start on freshly started emulator processes (decided 2026-11-29): after the device tests the
  # Android 9 emulator launched activities two to three times slower until rebooted, and after hours of guest reboots
  # the phone emulator's cold starts were 40% slower until its process was started again. Real devices are left alone.
  # Devices are measured one at a time: emulators share the host's one GPU, and measured together, one's frames waited
  # on the other's (docs/adr/0007-benchmarks.md).
  mapfile -t emulators < <("$adb" devices | awk '/^emulator-.*device$/{print $1}')
  mapfile -t phones < <("$adb" devices | awk '/\sdevice$/ && !/^emulator-/{print $1}')
  avds=()
  for serial in "${emulators[@]}"; do avds+=("$("$adb" -s "$serial" emu avd name | head -1 | tr -d '\r')"); done
  if [ "${#emulators[@]}" -gt 0 ]; then
    # The build's Gradle and Kotlin daemons (up to 10 GB) give their memory back before the emulators boot again: with
    # both alive, the system's out-of-memory guard killed a booting emulator (2026-11-30). The benchmark run starts a
    # fresh daemon afterwards.
    ./gradlew --stop --quiet
    for serial in "${emulators[@]}"; do "$adb" -s "$serial" emu kill > /dev/null; done
    while grep -q '^emulator-' <<< "$("$adb" devices)"; do sleep 2; done
    scripts/start-emulators.sh "${avds[@]}"
    # Let boot-time work (package scans, compilation) settle before measuring.
    sleep 60
    mapfile -t emulators < <("$adb" devices | awk '/^emulator-.*device$/{print $1}')
  fi
  # What a run leaves behind: its measurements, and its test results (checked below).
  kept_outputs=(connected_android_test_additional_output androidTest-results/connected)
  for kept in "${kept_outputs[@]}"; do rm -rf benchmark/*/build/outputs/"$kept"; done
  measured="build/benchmark-results"
  rm -rf "$measured"
  for serial in "${emulators[@]}" "${phones[@]}"; do
    ANDROID_SERIAL="$serial" ./gradlew --console=plain :benchmark:startup:connectedBenchmarkAndroidTest :benchmark:engine:connectedReleaseAndroidTest
    # Set aside, so the next device's run cannot clear this one's results.
    for module in benchmark/*/; do
      for kept in "${kept_outputs[@]}"; do
        output="${module}build/outputs/$kept"
        [ -d "$output" ] || continue
        mkdir -p "$measured/$module$kept"
        cp -r "$output/." "$measured/$module$kept"
        rm -rf "$output"
      done
    done
  done
  for module in "$measured"/benchmark/*/; do
    target="benchmark/$(basename "$module")/build/outputs"
    mkdir -p "$target"
    cp -r "$module." "$target"
  done
  python3 -I scripts/check-benchmarks.py

  # Gradle reports success when the test process crashes before any test starts (for example a missing
  # runner class), so the result files are checked as well: every module with UI tests must report
  # results (as must the end-to-end module, whose tests are its main sources), and no result may contain
  # failures, errors or an aborted run.
  echo "==> Instrumented test results"
  result_problems=0
  while IFS= read -r module_dir; do
    mapfile -t results < <(find "$module_dir/build/outputs/androidTest-results/connected" -name 'TEST-*.xml' 2>/dev/null)
    if [ "${#results[@]}" -eq 0 ]; then
      echo "FAIL  $module_dir: no instrumented test results" >&2
      result_problems=$((result_problems + 1))
      continue
    fi
    for avd in "${test_avds[@]}"; do
      if ! grep -qF "TEST-${avd}(AVD)" <<< "$(printf '%s\n' "${results[@]}")"; then
        echo "FAIL  $module_dir: no instrumented test results from $avd" >&2
        result_problems=$((result_problems + 1))
      fi
    done
    for result in "${results[@]}"; do
      if grep -qE 'failures="[1-9]|errors="[1-9]|name="testRunFailed"' "$result"; then
        echo "FAIL  $result" >&2
        result_problems=$((result_problems + 1))
      else
        echo "OK    $(basename "$result") in $module_dir: $(grep -oE 'tests="[0-9]+"' "$result" | head -1)"
      fi
    done
  done < <({ find . -path ./third_party/mupdf -prune -o -type d -path '*/src/androidTest' -print | sed 's#/src/androidTest$##'; echo ./e2e; } | sort)
  [ "$result_problems" -eq 0 ] || { echo "$result_problems instrumented test problem(s)." >&2; exit 1; }
fi

echo "==> All checks passed"
