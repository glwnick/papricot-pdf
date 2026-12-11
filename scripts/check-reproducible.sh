#!/usr/bin/env bash
# SPDX-FileCopyrightText: 2026 The Papricot Authors
# SPDX-License-Identifier: AGPL-3.0-or-later
# Builds the release APK and the release app bundle (what Google Play gets) twice from clean copies of the source
# tree at two different paths and requires each pair to be identical byte for byte. This is what lets anyone, F-Droid included, rebuild a published version from
# source and confirm it matches. On a difference, diffoscope shows where the builds diverge.
#
# The copies sit at different directory depths so that a build path leaking into the output is caught.
# The Gradle build cache is off, so the second build cannot reuse outputs of the first; downloaded dependencies are
# shared, which is fine because Gradle verifies their checksums.
set -euo pipefail
cd "$(dirname "$0")/.."
export ANDROID_HOME="${ANDROID_HOME:-$HOME/Android/Sdk}"

work="build/reproducible"
first="$work/a"
second="$work/second-copy/b"
apk="app/build/outputs/apk/release/app-release-unsigned.apk"
bundle="app/build/outputs/bundle/release/app-release.aab"
# The upload key is for scripts/build-release.sh alone; here both builds stay unsigned.
unset PAPRICOT_UPLOAD_KEYSTORE PAPRICOT_UPLOAD_KEY_ALIAS PAPRICOT_UPLOAD_KEYSTORE_PASSWORD PAPRICOT_UPLOAD_KEY_PASSWORD

copy_tree() {
  rm -rf "$1"
  mkdir -p "$1"
  rsync -a \
    --exclude='/.git/' --exclude='build/' --exclude='.gradle/' --exclude='.kotlin/' --exclude='.cxx/' --exclude='.externalNativeBuild/' \
    --exclude='.idea/' --exclude='__pycache__/' --exclude='/captures/' \
    ./ "$1/"
}

build_copy() {
  echo "==> Clean release build in $1"
  (cd "$1" && ./gradlew --console=plain --quiet --no-build-cache --no-configuration-cache :app:assembleRelease :app:bundleRelease)
}

rm -rf "$work"
copy_tree "$first"
copy_tree "$second"
start=$SECONDS
build_copy "$first"
build_copy "$second"
echo "Both builds took $((SECONDS - start)) s."

# compare <what> <path>: succeeds when the two builds' files at <path> are identical, else reports where they differ.
compare() {
  local what="$1" a="$first/$2" b="$second/$2"
  if cmp -s "$a" "$b"; then
    echo "OK    release $what is reproducible: $(sha256sum "$a" | cut -d' ' -f1) ($(stat -c %s "$a") bytes)"
    return 0
  fi
  echo "FAIL  the two release builds' ${what}s differ:" >&2
  sha256sum "$a" "$b" >&2
  # diffoscope's APK support needs a matching androguard version, so differing entries are found here and only
  # those extracted files are handed to diffoscope.
  local report_dir="build/reports/reproducible/$what"
  rm -rf "$report_dir"
  mkdir -p "$report_dir"
  python3 -I - "$a" "$b" "$report_dir" <<'PY'
import os, sys, zipfile
a, b, out = zipfile.ZipFile(sys.argv[1]), zipfile.ZipFile(sys.argv[2]), sys.argv[3]
names_a, names_b = a.namelist(), b.namelist()
if names_a != names_b:
    print(f"  entry lists differ: only first {sorted(set(names_a) - set(names_b))}, only second {sorted(set(names_b) - set(names_a))}")
for name in names_a:
    if name not in names_b:
        continue
    data_a, data_b = a.read(name), b.read(name)
    info_a, info_b = a.getinfo(name), b.getinfo(name)
    if data_a != data_b:
        print(f"  content differs: {name}")
        for side, data in (("first", data_a), ("second", data_b)):
            path = os.path.join(out, side, name)
            os.makedirs(os.path.dirname(path), exist_ok=True)
            open(path, "wb").write(data)
    elif (info_a.date_time, info_a.compress_type, info_a.external_attr) != (info_b.date_time, info_b.compress_type, info_b.external_attr):
        print(f"  metadata differs: {name}")
PY
  if command -v diffoscope >/dev/null && [ -d "$report_dir/first" ]; then
    diffoscope --exclude-directory-metadata=yes --text "$report_dir/diffoscope.txt" "$report_dir/first" "$report_dir/second" >/dev/null || true
    echo "Details: $report_dir/diffoscope.txt" >&2
  fi
  return 1
}

failed=0
compare APK "$apk" || failed=1
compare bundle "$bundle" || failed=1
[ "$failed" = 0 ] || exit 1
rm -rf "$work"
