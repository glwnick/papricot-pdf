// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.DocumentSource
import eu.gn33.papricot.core.engine.api.FileDescriptorSource
import eu.gn33.papricot.core.model.PageFont
import eu.gn33.papricot.core.storage.ImportedFont
import eu.gn33.papricot.core.storage.ImportedFonts
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import java.io.IOException
import java.io.RandomAccessFile

/** The fonts the reader added to the app, as the viewer writes with them (docs/adr/0078-fonts-for-added-text.md). */
interface AddedFonts {
    /** By name; null until [load]ed. */
    val all: StateFlow<List<ImportedFont>?>

    suspend fun load()

    /** The file of the font [id]; throws [IOException] if there is none, as after the reader removed it. */
    fun open(id: String): DocumentSource

    /** For an app without any. */
    object None : AddedFonts {
        override val all: StateFlow<List<ImportedFont>?> = MutableStateFlow(emptyList())

        override suspend fun load() = Unit

        override fun open(id: String): DocumentSource = throw IOException("No font $id")
    }

    companion object {
        /** Those kept in [fonts]. */
        fun of(fonts: ImportedFonts): AddedFonts = object : AddedFonts {
            override val all: StateFlow<List<ImportedFont>?> get() = fonts.all

            override suspend fun load() = fonts.load()

            override fun open(id: String): DocumentSource {
                val file = RandomAccessFile(fonts.fileOf(id), "r")
                return FileDescriptorSource(id, file.fd, file)
            }
        }
    }
}

/**
 * Gives the document of [session] each of the [fonts] text is written in, once, before the edit that needs it: also one made
 * again after the app was stopped. Text in a font that is gone is written in Noto Sans, as the engine does with one it does
 * not know. Only used by one coroutine at a time.
 */
internal class DocumentFonts(private val session: DocumentSession, private val fonts: AddedFonts, private val work: CoroutineDispatcher) {
    private val known = HashSet<String>()

    suspend fun readyFor(edit: DocumentEdit) {
        val content = when (edit) {
            is DocumentEdit.AddAnnotation -> edit.content
            is DocumentEdit.ChangeAnnotation -> edit.content
            else -> return
        }
        val id = (content.textStyle?.font as? PageFont.Added)?.id ?: return
        if (id in known) return
        try {
            withContext(work) { fonts.open(id).use { session.addFont(id, it) } }
            known += id
        } catch (expected: IOException) {
            // Removed since, or not to be read: the text is written without it.
        }
    }
}
