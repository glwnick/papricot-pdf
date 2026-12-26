#!/usr/bin/env bash
# SPDX-FileCopyrightText: 2026 The Papricot Authors
# SPDX-License-Identifier: AGPL-3.0-or-later
# Builds the Android App Bundle for Google Play, signed with the upload key, and checks it before it is uploaded
# (docs/adr/0032-play-release.md): app/build/outputs/bundle/release/app-release.aab.
#
#     scripts/build-release.sh              the release bundle, signed with the upload key (the publisher runs this)
#     scripts/build-release.sh --unsigned   the same bundle without a signature, to check the build
#
# The upload key never enters the repository. Point the script at it and it asks for the password, which is not
# saved anywhere:
#
#     export PAPRICOT_UPLOAD_KEYSTORE=/path/to/papricot-upload.jks
#     export PAPRICOT_UPLOAD_KEY_ALIAS=upload
#
# A signed bundle is built only from a clean, committed tree, so the source of every upload is a commit
# (the AGPL asks that users can get the source of what they run).
set -euo pipefail
cd "$(dirname "$0")/.."
export ANDROID_HOME="${ANDROID_HOME:-$HOME/Android/Sdk}"

OUT=app/build/outputs/bundle/release/app-release.aab
SIGNED=1
case "${1:-}" in
  "") ;;
  --unsigned) SIGNED=0 ;;
  *) echo "usage: scripts/build-release.sh [--unsigned]" >&2; exit 2 ;;
esac

fail() { echo "FAIL: $*" >&2; exit 1; }

if [ "$SIGNED" = 1 ]; then
  [ -z "$(git status --porcelain)" ] || fail "the tree has uncommitted changes: commit them first, so the upload has a commit"
  : "${PAPRICOT_UPLOAD_KEYSTORE:?set it to the upload keystore (see the top of this script)}"
  : "${PAPRICOT_UPLOAD_KEY_ALIAS:?set it to the alias of the upload key}"
  [ -f "$PAPRICOT_UPLOAD_KEYSTORE" ] || fail "no keystore at $PAPRICOT_UPLOAD_KEYSTORE"
  if [ -z "${PAPRICOT_UPLOAD_KEYSTORE_PASSWORD:-}" ]; then
    read -r -s -p "Upload keystore password: " PAPRICOT_UPLOAD_KEYSTORE_PASSWORD
    echo
  fi
  # keytool gives a new key the keystore's password unless told otherwise.
  export PAPRICOT_UPLOAD_KEYSTORE PAPRICOT_UPLOAD_KEY_ALIAS PAPRICOT_UPLOAD_KEYSTORE_PASSWORD
  export PAPRICOT_UPLOAD_KEY_PASSWORD="${PAPRICOT_UPLOAD_KEY_PASSWORD:-$PAPRICOT_UPLOAD_KEYSTORE_PASSWORD}"
else
  unset PAPRICOT_UPLOAD_KEYSTORE PAPRICOT_UPLOAD_KEY_ALIAS PAPRICOT_UPLOAD_KEYSTORE_PASSWORD PAPRICOT_UPLOAD_KEY_PASSWORD
fi

rm -f "$OUT"
# No configuration cache: it would keep the signing variables' values in its cache on disk.
./gradlew --console=plain --quiet --no-configuration-cache clean :app:bundleRelease :app:checkReleaseManifestPermissions
[ -f "$OUT" ] || fail "the build made no bundle"

manifest="$(find app/build/intermediates/merged_manifests/release -name AndroidManifest.xml | head -1)"
[ -n "$manifest" ] || fail "no merged manifest to check"
# value <attribute>: that attribute's first value in the merged manifest.
value() { sed -n -E "s/.*$1=\"([^\"]*)\".*/\1/p" "$manifest" | head -1; }
target="$(value android:targetSdkVersion)"
version_code="$(value android:versionCode)"
permissions="$(sed -n -E 's/.*<uses-permission[^>]*android:name="([^"]+)".*/\1/p' "$manifest" | sort | xargs)"

echo "$OUT, $(du -h "$OUT" | cut -f1)"
echo "  package $(value package), version $(value android:versionName), version code $version_code"
echo "  targets API $target, permissions: ${permissions:-none}"

# Google Play has asked new apps and updates for API 36 since 2026-08-31.
[ "$target" -ge 36 ] || fail "Google Play wants API 36 or newer: targetSdk in gradle/libs.versions.toml"
# The app's allowlist: AndroidX's private permission, and the lock of saved signatures (docs/adr/0057-signature-vault.md).
allowed="$(sed -e '/^#/d' -e '/^$/d' -e 's/${applicationId}/eu.gn33.papricot/' app/permissions-allowlist.txt | sort | xargs)"
[ "$permissions" = "$allowed" ] || fail "permissions differ from app/permissions-allowlist.txt: $permissions"
[ "$(grep -c 'android:debuggable="true"' "$manifest" || true)" -eq 0 ] || fail "the bundle is debuggable"
# Google Play reads the R8 mapping and the native symbols from the bundle, for readable crash stacks in its console.
contents="$(unzip -Z1 "$OUT")"
grep -qx 'BUNDLE-METADATA/com.android.tools.build.obfuscation/proguard.map' <<<"$contents" || fail "the bundle has no R8 mapping"
grep -q '^BUNDLE-METADATA/com.android.tools.build.debugsymbols/' <<<"$contents" || fail "the bundle has no native symbols"
scripts/check-native-libs.sh "$OUT" >/dev/null || fail "native libraries: run scripts/check-native-libs.sh $OUT"

if [ "$SIGNED" = 1 ]; then
  # Counted, not `grep -q`: that stops reading at the first match, which fails the pipe under pipefail.
  [ "$(jarsigner -verify "$OUT" | grep -c 'jar verified' || true)" -gt 0 ] || fail "the bundle's signature does not verify"
  echo "  signed with the upload key $PAPRICOT_UPLOAD_KEY_ALIAS, from commit $(git rev-parse HEAD)"
  echo "  SHA-256 $(sha256sum "$OUT" | cut -d' ' -f1)"
  echo "  record both in docs/releases.md; the next upload needs version code $((version_code + 1))"
else
  echo "  not signed: Google Play does not take this one"
fi
