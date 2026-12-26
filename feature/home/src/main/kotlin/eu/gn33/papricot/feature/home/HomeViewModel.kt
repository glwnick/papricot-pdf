// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import eu.gn33.papricot.core.settings.SettingsRepository
import eu.gn33.papricot.core.storage.DocumentAccess
import eu.gn33.papricot.core.storage.DocumentAvailability
import eu.gn33.papricot.core.storage.RecentDocument
import eu.gn33.papricot.core.storage.RecentDocuments
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import javax.inject.Inject

/** What home shows (ADR 0017). */
sealed interface HomeUiState {
    /** The list is being read, for the moment after the app starts. */
    data object Loading : HomeUiState

    /**
     * The recent documents matching [query], [favorites] first; [hasRecents] says whether there are any at all, so
     * a search that matches nothing is not mistaken for an empty history.
     */
    data class Ready(
        val favorites: List<RecentDocument>,
        val others: List<RecentDocument>,
        val query: String,
        val hasRecents: Boolean,
        val historyOff: Boolean,
        /** Nothing opened is added to the history (docs/adr/0031-privacy-controls.md). */
        val incognito: Boolean = false,
    ) : HomeUiState
}

/** Something home must act on once. */
sealed interface HomeEvent {
    data class Open(val uri: String) : HomeEvent

    /** [document] is no longer there: deleted or moved. */
    data class Missing(val document: RecentDocument) : HomeEvent

    /** The app may no longer read [document], which may well still be there (docs/adr/0063-lent-documents.md). */
    data class AccessEnded(val document: RecentDocument) : HomeEvent

    /** [document] is off the list until the user undoes it, or is removed for good ([HomeViewModel.confirmRemove]). */
    data class Removed(val document: RecentDocument) : HomeEvent

    /** A change the user asked for could not be stored, as when the storage is full; everything is as it was. */
    data object NotSaved : HomeEvent
}

/**
 * Home's recent documents (ADR 0017): searching, favorites, removing, clearing and the history switch; a recent is
 * opened only once it is known to be readable. Belongs to the activity, like the viewer's ViewModel.
 */
@HiltViewModel
class HomeViewModel internal constructor(
    private val recents: RecentDocuments,
    private val settings: SettingsRepository,
    private val availability: DocumentAvailability,
    private val io: CoroutineDispatcher,
) : ViewModel() {
    @Inject
    constructor(recents: RecentDocuments, settings: SettingsRepository, availability: DocumentAvailability) :
        this(recents, settings, availability, Dispatchers.IO)

    private val query = MutableStateFlow("")

    /**
     * Documents the user removed that can still come back with "Undo", by when they were last opened: one opened again
     * since is back on the list, and stays.
     */
    private val removing = MutableStateFlow(emptyMap<String, Long>())
    private val events = Channel<HomeEvent>(Channel.BUFFERED)

    /** Each event is delivered once. */
    val homeEvents: Flow<HomeEvent> = events.receiveAsFlow()

    val state: StateFlow<HomeUiState> = combine(recents.all, settings.settings, query, removing) { stored, current, text, removed ->
        val all = stored.filterNot { removed[it.uri] == it.lastOpenedAt }
        val words = text.trim()
        val matching = if (words.isEmpty()) all else all.filter { it.displayName.contains(words, ignoreCase = true) }
        HomeUiState.Ready(
            matching.filter { it.favorite },
            matching.filterNot { it.favorite },
            text,
            all.isNotEmpty(),
            current.historyOff,
            current.incognito,
        )
    }.flowOn(io).stateIn(viewModelScope, SharingStarted.Eagerly, HomeUiState.Loading)

    /** Nothing more than creating the ViewModel: reading starts at once. Named so its callers say why they create it. */
    fun startLoading() = Unit

    fun search(text: String) {
        query.value = text
    }

    /** Opens [document] if it can still be read, otherwise says why not. */
    fun open(document: RecentDocument) {
        viewModelScope.launch {
            events.send(
                when (withContext(io) { availability.accessTo(document.uri) }) {
                    DocumentAccess.Readable -> HomeEvent.Open(document.uri)
                    DocumentAccess.Ended -> HomeEvent.AccessEnded(document)
                    DocumentAccess.Gone -> HomeEvent.Missing(document)
                },
            )
        }
    }

    fun setFavorite(document: RecentDocument, favorite: Boolean) {
        change { recents.setFavorite(document.uri, favorite) }
    }

    /** Takes [document] off the list at once; it is removed for good by [confirmRemove], or comes back by [undoRemove]. */
    fun remove(document: RecentDocument) {
        removing.update { it + (document.uri to document.lastOpenedAt) }
        viewModelScope.launch { events.send(HomeEvent.Removed(document)) }
    }

    fun undoRemove(document: RecentDocument) {
        removing.update { if (it[document.uri] == document.lastOpenedAt) it - document.uri else it }
    }

    /** Removes [document] for good, with its permission and thumbnail, unless it was opened again since. */
    fun confirmRemove(document: RecentDocument) {
        change {
            recents.remove(document.uri, document.lastOpenedAt).also { undoRemove(document) }
        }
    }

    fun clear() {
        change { recents.clear() }
    }

    /** Turning history off deletes the list first, so nothing is kept from the moment the user asked. */
    fun setHistoryOff(off: Boolean) {
        change {
            if (off && !recents.clear()) return@change false
            try {
                settings.setHistoryOff(off)
                true
            } catch (expected: IOException) {
                false
            }
        }
    }

    fun setIncognito(on: Boolean) {
        change {
            try {
                settings.setIncognito(on)
                true
            } catch (expected: IOException) {
                false
            }
        }
    }

    /** Makes a change the user asked for; if [block] says it could not be stored, home tells them. */
    private fun change(block: suspend () -> Boolean) {
        viewModelScope.launch { if (!block()) events.send(HomeEvent.NotSaved) }
    }

    /** The thumbnail file of [document], read off the main thread. */
    suspend fun thumbnail(document: RecentDocument): File? = withContext(io) { recents.thumbnail(document.uri) }
}
