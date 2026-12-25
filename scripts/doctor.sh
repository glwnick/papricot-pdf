#!/usr/bin/env bash
# SPDX-FileCopyrightText: 2026 The Papricot Authors
# SPDX-License-Identifier: AGPL-3.0-or-later
# Checks that this machine has everything needed to build and test Papricot.
# Exit code 0 means every required item is present; 1 means something required is missing.
# Usage: scripts/doctor.sh
set -u

NDK_VERSION="30.0.16248370"
COMPILE_SDK="37.2"
BUILD_TOOLS="37.0.0"
JDK_MAJOR="21"
SYSTEM_IMAGES=(28 30 33 35 37.0)
AVDS=(ol_phone_api37 ol_tablet_api37 ol_fold_api37 ol_lowend_api28)
MIN_FREE_DISK_GB=20

failures=0
warnings=0

if [ -t 1 ]; then
  green=$'\e[32m'; red=$'\e[31m'; yellow=$'\e[33m'; bold=$'\e[1m'; reset=$'\e[0m'
else
  green=""; red=""; yellow=""; bold=""; reset=""
fi

ok()   { printf '  %sOK%s      %s\n' "$green" "$reset" "$1"; }
fail() { printf '  %sMISSING%s %s\n          fix: %s\n' "$red" "$reset" "$1" "$2"; failures=$((failures + 1)); }
warn() { printf '  %sWARN%s    %s\n          fix: %s\n' "$yellow" "$reset" "$1" "$2"; warnings=$((warnings + 1)); }
section() { printf '\n%s%s%s\n' "$bold" "$1" "$reset"; }

section "Machine"
if [ -r /dev/kvm ] && [ -w /dev/kvm ]; then
  ok "KVM accessible (hardware-accelerated emulators)"
else
  fail "KVM not accessible" "enable virtualization in firmware and add your user to the kvm group"
fi
mem_gb=$(awk '/MemTotal/ {printf "%d", $2 / 1024 / 1024}' /proc/meminfo)
if [ "$mem_gb" -ge 16 ]; then ok "RAM ${mem_gb} GB"; else warn "RAM ${mem_gb} GB (16 GB or more recommended)" "close other apps while running emulators"; fi
free_gb=$(df -BG --output=avail "$HOME" | tail -1 | tr -dc '0-9')
if [ "$free_gb" -ge "$MIN_FREE_DISK_GB" ]; then ok "Free disk ${free_gb} GB"; else fail "Free disk ${free_gb} GB (need ${MIN_FREE_DISK_GB} GB)" "free up disk space"; fi

section "Java"
if command -v javac >/dev/null 2>&1; then
  ok "javac on PATH ($(javac -version 2>&1))"
else
  fail "javac (full JDK) not found" "sudo apt install openjdk-${JDK_MAJOR}-jdk"
fi
if [ -x "/usr/lib/jvm/java-${JDK_MAJOR}-openjdk-amd64/bin/javac" ]; then
  ok "JDK ${JDK_MAJOR} installed (Gradle toolchain)"
else
  fail "JDK ${JDK_MAJOR} not installed" "sudo apt install openjdk-${JDK_MAJOR}-jdk"
fi

section "Android SDK"
sdk="${ANDROID_HOME:-}"
if [ -z "$sdk" ]; then
  if [ -d "$HOME/Android/Sdk" ]; then
    sdk="$HOME/Android/Sdk"
    warn "ANDROID_HOME not set (using $sdk)" "add 'export ANDROID_HOME=\$HOME/Android/Sdk' to ~/.profile"
  else
    fail "Android SDK not found" "install the Android SDK command-line tools to ~/Android/Sdk"
    sdk="/nonexistent"
  fi
else
  ok "ANDROID_HOME=$sdk"
fi
check_dir() { if [ -d "$sdk/$1" ]; then ok "$2"; else fail "$2" "$3"; fi; }
check_dir "cmdline-tools/latest" "cmdline-tools" "install Android SDK command-line tools"
check_dir "platform-tools" "platform-tools (adb)" "sdkmanager --install platform-tools"
check_dir "emulator" "emulator" "sdkmanager --install emulator"
check_dir "platforms/android-${COMPILE_SDK}" "platform android-${COMPILE_SDK}" "sdkmanager --install 'platforms;android-${COMPILE_SDK}'"
check_dir "build-tools/${BUILD_TOOLS}" "build-tools ${BUILD_TOOLS}" "sdkmanager --install 'build-tools;${BUILD_TOOLS}'"
check_dir "ndk/${NDK_VERSION}" "NDK ${NDK_VERSION}" "sdkmanager --install 'ndk;${NDK_VERSION}'"
for api in "${SYSTEM_IMAGES[@]}"; do
  check_dir "system-images/android-${api}/default/x86_64" "AOSP system image API ${api}" \
    "sdkmanager --install 'system-images;android-${api};default;x86_64'"
done

section "Emulators (AVDs)"
avd_home="${ANDROID_AVD_HOME:-$HOME/.android/avd}"
for avd in "${AVDS[@]}"; do
  if [ -f "$avd_home/${avd}.ini" ]; then ok "AVD $avd"; else fail "AVD $avd" "scripts/create-avds.sh"; fi
done

section "Native build tools"
for tool in cmake ninja make; do
  if command -v "$tool" >/dev/null 2>&1; then ok "$tool"; else fail "$tool" "sudo apt install ${tool/ninja/ninja-build}"; fi
done

section "PDF validators and release tools"
check_tool() { if command -v "$1" >/dev/null 2>&1; then ok "$1 ($2)"; else fail "$1 ($2)" "$3"; fi; }
check_tool qpdf "structural validation" "sudo apt install qpdf"
check_tool pdftoppm "Poppler rendering" "sudo apt install poppler-utils"
check_tool gs "Ghostscript rendering" "sudo apt install ghostscript"
check_tool node "pdf.js rendering" "install Node.js 22.13 or newer"
check_tool python3 "pypdfium2 rendering" "install Python 3"
check_tool diffoscope "reproducible-build comparison" "sudo apt install diffoscope"
check_tool reuse "license header check" "sudo apt install reuse"
check_tool rsync "copy for the license header check" "sudo apt install rsync"
if python3 -I -c "import PIL" 2>/dev/null; then ok "python3 Pillow (round-trip image comparison)"; else fail "python3 Pillow (round-trip image comparison)" "sudo apt install python3-pil"; fi
if python3 -I tools/interop/fetch.py --verify >/dev/null 2>&1; then ok "PDFium, pdf.js and pyHanko (checks of written and signed files)"; else fail "PDFium, pdf.js and pyHanko (checks of written and signed files)" "python3 -I tools/interop/fetch.py"; fi

printf '\n'
if [ "$failures" -eq 0 ]; then
  printf '%sAll required items present%s (%d warnings).\n' "$green" "$reset" "$warnings"
  exit 0
fi
printf '%s%d required item(s) missing%s, %d warning(s).\n' "$red" "$failures" "$reset" "$warnings"
exit 1
