// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.testing.engine

import android.content.Context
import eu.gn33.papricot.core.engine.api.ByteArraySource
import eu.gn33.papricot.core.engine.api.DocumentSource
import java.io.File

/** Reads the asset at [path] into memory, for instrumented tests. */
fun Context.assetSource(path: String): DocumentSource =
    ByteArraySource(path.substringAfterLast('/'), assets.open(path).use { it.readBytes() })

/** Copies the asset at [path] into [directory] and returns the file, for tests that need a real file. */
fun Context.copyAssetToFile(path: String, directory: File): File {
    val file = File(directory, path.substringAfterLast('/'))
    assets.open(path).use { input -> file.outputStream().use { input.copyTo(it) } }
    return file
}
