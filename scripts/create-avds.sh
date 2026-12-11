#!/usr/bin/env bash
# SPDX-FileCopyrightText: 2026 The Papricot Authors
# SPDX-License-Identifier: AGPL-3.0-or-later
# Creates the emulators used for manual and E2E testing of Papricot.
# Existing AVDs with the same names are left untouched.
# Usage: scripts/create-avds.sh
set -euo pipefail

sdk="${ANDROID_HOME:-$HOME/Android/Sdk}"
avdmanager="$sdk/cmdline-tools/latest/bin/avdmanager"
avd_home="${ANDROID_AVD_HOME:-$HOME/.android/avd}"

# name | system image API | device profile | RAM in MB | data partition size
avds=(
  "ol_phone_api37|37.0|pixel_9|4096|8G"
  "ol_tablet_api37|37.0|pixel_tablet|4096|8G"
  "ol_fold_api37|37.0|pixel_9_pro_fold|4096|8G"
  "ol_lowend_api28|28|pixel_3a|2048|4G"
)

for entry in "${avds[@]}"; do
  IFS='|' read -r name api device ram data <<<"$entry"
  if [ -f "$avd_home/${name}.ini" ]; then
    echo "exists: $name"
    continue
  fi
  echo "creating: $name (API $api, $device, ${ram} MB RAM)"
  # avdmanager prints harmless "Could not load devices from .../devices.xml" errors for
  # system images that ship no extra device profiles; drop those, keep every other error.
  { echo "no" | "$avdmanager" create avd \
    --name "$name" \
    --package "system-images;android-${api};default;x86_64" \
    --device "$device"; } 2>&1 >/dev/null | { grep -v 'devices.xml' >&2 || true; }
  config="$avd_home/${name}.avd/config.ini"
  # Apply RAM, storage and input settings; replace existing keys, append missing ones.
  for kv in "hw.ramSize=${ram}" "disk.dataPartition.size=${data}" "hw.keyboard=yes" "hw.gpu.enabled=yes" "hw.gpu.mode=auto"; do
    key="${kv%%=*}"
    if grep -q "^${key}[ ]*=" "$config"; then
      sed -i "s|^${key}[ ]*=.*|${kv}|" "$config"
    else
      echo "$kv" >>"$config"
    fi
  done
done

echo "done. List with: $avdmanager list avd -c"
