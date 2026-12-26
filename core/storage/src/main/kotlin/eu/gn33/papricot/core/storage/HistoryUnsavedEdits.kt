// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.storage

import eu.gn33.papricot.core.engine.api.DocumentEdit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import java.io.File

/**
 * The files the history keeps for documents on its list besides their entries: [thumbnails] (ADR 0017) and the logs of
 * [unsavedEdits] (docs/adr/0037-unsaved-edits.md). Both go with the entry.
 */
class HistoryFiles(val thumbnails: ThumbnailStore, val unsavedEdits: UnsavedEditStore) {
    companion object {
        /** Files in [folder] with default sizes, as tests want them. */
        fun inFolder(folder: File, appVersion: Long = 1): HistoryFiles =
            HistoryFiles(ThumbnailStore(File(folder, "thumbnails")), UnsavedEditStore(File(folder, UnsavedEditStore.FOLDER)) { appVersion })
    }
}

/**
 * [UnsavedEdits] in [store], for the documents the history [keeps]: every call is queued and carried out in order in
 * [scope], one at a time, so the viewer never waits for storage while editing.
 */
internal class HistoryUnsavedEdits(
    private val store: UnsavedEditStore,
    scope: CoroutineScope,
    private val keeps: suspend (uri: String) -> Boolean,
) : UnsavedEdits {
    private val queue = Channel<suspend () -> Unit>(Channel.UNLIMITED)

    init {
        scope.launch { for (job in queue) job() }
    }

    override suspend fun kept(uri: String): KeptEdits? {
        val kept = CompletableDeferred<KeptEdits?>()
        queue.trySend { kept.complete(store.read(uri)) }
        return kept.await()
    }

    override fun start(uri: String, fingerprint: FileFingerprint, steps: List<EditStep>) {
        val files = steps.flatMap { it.shared() }
        queue.trySend { files.closedAfter { if (keeps(uri)) store.start(uri, fingerprint, steps) } }
    }

    override fun add(uri: String, step: EditStep) {
        val files = step.shared()
        queue.trySend { files.closedAfter { if (keeps(uri)) store.add(uri, step) } }
    }

    override fun forget(uri: String) {
        queue.trySend { store.delete(uri) }
    }
}

/** The file this step puts in, kept open for the log until it is its turn to be written. */
private fun EditStep.shared(): List<SharedFile> =
    listOfNotNull((((this as? EditStep.Edit)?.edit as? DocumentEdit.InsertPages)?.file as? SharedFile)?.share())

private suspend fun List<SharedFile>.closedAfter(write: suspend () -> Unit) = try {
    write()
} finally {
    forEach { it.close() }
}
