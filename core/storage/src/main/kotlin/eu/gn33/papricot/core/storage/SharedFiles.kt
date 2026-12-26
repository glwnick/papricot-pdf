// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.storage

import android.content.Context
import android.net.Uri
import androidx.core.content.FileProvider
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.UUID

/**
 * Files made to be handed to another app through Android's share sheet (docs/adr/0072-pdf-to-pictures.md). They stay in the app's
 * private cache, where only an app the reader chooses is let in, one file at a time.
 */
interface SharedFiles {
    /** A new, empty folder for the files of one share. Throws [IOException] if there is no room. */
    suspend fun newFolder(): File

    /** What another app reads [file], in such a folder, by. */
    fun addressOf(file: File): Uri

    companion object {
        /** Nothing can be shared. */
        val None: SharedFiles = object : SharedFiles {
            override suspend fun newFolder(): File = throw IOException("Nothing is shared")

            override fun addressOf(file: File): Uri = Uri.EMPTY
        }
    }
}

/** [SharedFiles] that [SharedFilesProvider] hands out. */
class ProvidedSharedFiles(
    private val context: Context,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val now: () -> Long = System::currentTimeMillis,
) : SharedFiles {
    private val all get() = File(context.cacheDir, FOLDER)

    override suspend fun newFolder(): File = withContext(io) {
        removeOld()
        File(all, UUID.randomUUID().toString()).also { if (!it.mkdirs()) throw IOException("$it cannot be made") }
    }

    /** Removes what was shared more than a day ago: the app it went to may take its time, so nothing says when it is done. */
    suspend fun removeOld() = withContext(io) {
        for (folder in all.listFiles().orEmpty()) if (now() - folder.lastModified() > KEPT_MS) folder.deleteRecursively()
    }

    override fun addressOf(file: File): Uri = FileProvider.getUriForFile(context, "${context.packageName}.shared", file)

    private companion object {
        /** As `shared_files.xml` says. */
        const val FOLDER = "shared"
        const val KEPT_MS = 24 * 60 * 60 * 1000L
    }
}

/** Lets the apps the reader shares files with read them, and nothing else. */
class SharedFilesProvider : FileProvider()
