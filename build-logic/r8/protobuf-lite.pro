# SPDX-FileCopyrightText: 2026 The Papricot Authors
# SPDX-License-Identifier: AGPL-3.0-or-later

# Protobuf lite finds the fields of generated messages by name when it reads and writes them, and the library ships
# no R8 rules of its own: without this, a release build crashes reading the settings ("No field historyOff_").
-keepclassmembers class * extends com.google.protobuf.GeneratedMessageLite {
    <fields>;
}
