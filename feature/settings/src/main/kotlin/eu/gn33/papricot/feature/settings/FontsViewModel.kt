// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.settings

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import eu.gn33.papricot.core.engine.api.DocumentSource
import eu.gn33.papricot.core.engine.api.EngineDiedException
import eu.gn33.papricot.core.engine.api.FontReading
import eu.gn33.papricot.core.storage.DocumentSources
import eu.gn33.papricot.core.storage.FontAdded
import eu.gn33.papricot.core.storage.ImportedFont
import eu.gn33.papricot.core.storage.ImportedFonts
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import java.io.IOException
import javax.inject.Inject

/** Something the fonts screen says once. */
internal sealed interface FontsEvent {
    /** What became of the files picked. */
    data class Added(val fonts: List<FontAdded>) : FontsEvent

    /** A font is off the list, and can be put back. */
    data class Removed(val font: ImportedFont) : FontsEvent

    /** A change could not be stored. */
    data object NotSaved : FontsEvent
}

/** The fonts for text written on pages (docs/adr/0078-fonts-for-added-text.md). */
@HiltViewModel
class FontsViewModel @Inject constructor(private val imported: ImportedFonts, private val sources: DocumentSources) : ViewModel() {
    internal val fonts: StateFlow<List<ImportedFont>?> = imported.all

    private val adding = MutableStateFlow(false)

    /** Files are being read. */
    internal val busy: StateFlow<Boolean> = adding.asStateFlow()

    private val sent = Channel<FontsEvent>(Channel.BUFFERED)
    internal val events: Flow<FontsEvent> = sent.receiveAsFlow()

    init {
        val _ = change { imported.load() }
    }

    internal fun add(files: List<Uri>) = addFrom(files.map { uri -> suspend { sources.open(uri) } })

    /** Adds the fonts of the files each of [opening] opens, one after the other. */
    internal fun addFrom(opening: List<suspend () -> DocumentSource>) {
        if (opening.isEmpty() || !adding.compareAndSet(expect = false, update = true)) return
        change { sent.send(FontsEvent.Added(opening.map { added(it) })) }.invokeOnCompletion { adding.value = false }
    }

    private suspend fun added(open: suspend () -> DocumentSource): FontAdded {
        val source = try {
            open()
        } catch (expected: IOException) {
            return FontAdded.Refused(FontReading.ReadError)
        } catch (expected: SecurityException) {
            return FontAdded.Refused(FontReading.ReadError)
        }
        return try {
            source.use { imported.add(it) }
        } catch (expected: EngineDiedException) {
            // What ends the engine is no font to keep.
            FontAdded.Refused(FontReading.NoFont)
        }
    }

    internal fun remove(font: ImportedFont) = change {
        if (imported.remove(font.id)) sent.send(FontsEvent.Removed(font))
    }

    internal fun putBack(font: ImportedFont) = change { imported.restore(font.id) }

    private fun change(block: suspend () -> Unit): Job = viewModelScope.launch {
        try {
            block()
        } catch (expected: IOException) {
            sent.send(FontsEvent.NotSaved)
        }
    }
}
