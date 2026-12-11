#!/usr/bin/env bash
# SPDX-FileCopyrightText: 2026 The Papricot Authors
# SPDX-License-Identifier: AGPL-3.0-or-later
# Checks every native library inside an APK, library or app bundle for 16 KB page alignment and security hardening:
# 16 KB LOAD alignment for 64-bit ABIs (required by Google Play for Android 15+ targets), full RELRO + BIND_NOW,
# non-executable stack, stack protector and FORTIFY usage.
# Usage: scripts/check-native-libs.sh path/to/app.apk|library.aar|app.aab
set -euo pipefail

apk="${1:?usage: scripts/check-native-libs.sh path/to/app.apk}"
sdk="${ANDROID_HOME:-$HOME/Android/Sdk}"
ndk_version=$(grep -E '^ndk = ' "$(dirname "$0")/../gradle/libs.versions.toml" | cut -d'"' -f2)
readelf="$sdk/ndk/$ndk_version/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-readelf"
[ -x "$readelf" ] || { echo "llvm-readelf not found at $readelf" >&2; exit 1; }

work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
unzip -q -o "$apk" 'lib/*' 'jni/*' 'base/lib/*' -d "$work" 2>/dev/null || true

mapfile -t libs < <(find "$work" -name '*.so' 2>/dev/null | sort)
if [ "${#libs[@]}" -eq 0 ]; then
  echo "No native libraries in $apk"
  exit 0
fi

failures=0
for lib in "${libs[@]}"; do
  name="${lib#"$work"/}"
  problems=()
  headers=$("$readelf" -lW "$lib")
  dynamic=$("$readelf" -dW "$lib")
  symbols=$("$readelf" --dyn-syms -W "$lib")

  # 64-bit libraries must align every LOAD segment to at least 16 KB (0x4000); 32-bit Android always
  # uses 4 KB pages, so Google's 16 KB requirement does not apply to armeabi-v7a.
  # Here-strings instead of `echo | grep -q`: with pipefail, grep -q exiting early would fail the pipe.
  case "$name" in
    */arm64-v8a/* | */x86_64/*) min_align=$((0x4000)) ;;
    *) min_align=$((0x1000)) ;;
  esac
  while read -r align; do
    if [ $((align)) -lt "$min_align" ]; then problems+=("LOAD alignment $align below $(printf '0x%x' "$min_align")"); break; fi
  done < <(awk '$1 == "LOAD" {print $NF}' <<<"$headers")

  grep -q 'GNU_RELRO' <<<"$headers" || problems+=("no RELRO")
  grep -qE 'BIND_NOW|FLAGS_1.*NOW' <<<"$dynamic" || problems+=("no BIND_NOW (partial RELRO only)")
  grep -q 'GNU_STACK' <<<"$headers" || problems+=("no GNU_STACK header")
  if awk '$1 == "GNU_STACK" {print $(NF-1)}' <<<"$headers" | grep -q 'E'; then problems+=("executable stack"); fi
  grep -q '__stack_chk_fail' <<<"$symbols" || problems+=("no stack protector")
  grep -qE '__[a-z_]+_chk' <<<"$symbols" || problems+=("no FORTIFY checks")
  if grep -qE '\(TEXTREL\)' <<<"$dynamic"; then problems+=("text relocations"); fi

  if [ "${#problems[@]}" -eq 0 ]; then
    echo "OK    $name"
  else
    echo "FAIL  $name: ${problems[*]}"
    failures=$((failures + 1))
  fi
done

[ "$failures" -eq 0 ] || { echo "$failures native librar(y/ies) failed the checks." >&2; exit 1; }
echo "All ${#libs[@]} native libraries pass."
