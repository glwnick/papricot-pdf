// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.organize

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope

/** Keeps the files to merge for as long as their screen is on the way back; leaving it stops what is under way. */
internal class MergeViewModel(tools: FileTools, private val saved: SavedStateHandle, kind: OutputKind) : ViewModel() {
    val files = FilesToMerge(tools, viewModelScope, saved, kind)

    /** Whether the reader was offered to choose files, or came with some. */
    private val isStarted: Boolean get() = saved.get<Boolean>(STARTED) == true

    /** Begins with the files at [uris], or has the reader [pick] some if there are none; only the first time. */
    fun start(uris: List<String>, pick: () -> Unit) {
        if (isStarted) return
        saved[STARTED] = true
        if (uris.isEmpty()) pick() else files.add(uris)
    }

    private companion object {
        const val STARTED = "started"
    }
}
