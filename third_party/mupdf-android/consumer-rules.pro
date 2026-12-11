# SPDX-FileCopyrightText: 2026 The Papricot Authors
# SPDX-License-Identifier: AGPL-3.0-or-later
#
# MuPDF's native code finds the classes, fields, methods and constructors of its Java bindings by name
# (third_party/mupdf/platform/java/mupdf_native.c), so R8 must neither remove nor rename anything in them.
# Without this rule release builds could not open any PDF: the engine process failed on its first call
# (found by the open-document benchmark, docs/adr/0007-benchmarks.md).
-keep class com.artifex.mupdf.fitz.** { *; }
