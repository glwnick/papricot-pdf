// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.settings

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import eu.gn33.papricot.core.storage.CrashLog
import eu.gn33.papricot.core.storage.recordProcessExits
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import javax.inject.Inject

/** A crash report as the screens show it. */
data class CrashReport(val time: Long, val text: String) {
    /**
     * The error's own line without its package, such as "IllegalStateException: …", or the first line after the app's
     * details.
     */
    val summary: String
        get() {
            val lines = text.lines().filter { it.isNotBlank() }
            return lines.firstOrNull { ERROR.containsMatchIn(it) }?.trim()?.replace(PACKAGE, "$1")
                ?: lines.firstOrNull { it.startsWith("Process:") }?.let { lines.getOrNull(lines.indexOf(it) + 1) }?.trim()
                ?: lines.lastOrNull().orEmpty()
        }

    private companion object {
        val ERROR = Regex("""^\s*(?:Caused by: )?[\w$.]+(?:Exception|Error)\b""")
        val PACKAGE = Regex("""^((?:Caused by: )?)(?:[a-z_][\w]*\.)+""")
    }
}

/**
 * The crash reports (docs/adr/0030-settings-about-licenses.md): read from the crash log when the screen opens ([load]),
 * with the process ends Android recorded since the last look added first; deleting one or all hides them at once and
 * deletes them for good once the user can no longer undo it ([confirmDelete]). Belongs to the activity, like the
 * app's other ViewModels.
 */
@HiltViewModel
class CrashReportsViewModel internal constructor(private val log: Reports, private val io: CoroutineDispatcher) : ViewModel() {
    @Inject
    constructor(log: CrashLog, @ApplicationContext context: Context) : this(
        Reports.of(log) { log.recordProcessExits(context) },
        Dispatchers.IO
    )

    /** The crash log as this screen uses it. */
    internal interface Reports {
        suspend fun all(): List<CrashReport>

        fun delete(times: Set<Long>)

        companion object {
            fun of(log: CrashLog, beforeReading: () -> Unit) = object : Reports {
                override suspend fun all(): List<CrashReport> {
                    beforeReading()
                    return log.reports().map { CrashReport(it.time, it.text) }
                }

                override fun delete(times: Set<Long>) {
                    val _ = log.delete(times)
                }
            }
        }
    }

    private val stored = MutableStateFlow<List<CrashReport>?>(null)
    private val deleting = MutableStateFlow<Set<Long>>(emptySet())

    /** Reading and deleting take turns, so a read that started before a deletion never brings its reports back. */
    private val files = Mutex()

    /**
     * The reports the user deleted last and can still undo, which a screen made again after a configuration change
     * offers back; empty once undone or deleted for good.
     */
    var undoable: Set<Long> = emptySet()
        private set

    /** Newest first; null until read. */
    val reports: StateFlow<List<CrashReport>?> = combine(stored, deleting) { all, hidden -> all?.filterNot { it.time in hidden } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** Reads the reports again, as each time the screen opens; what is being deleted stays hidden. */
    fun load() {
        viewModelScope.launch { files.withLock { stored.value = withContext(io) { log.all() } } }
    }

    /** Reads the reports if nothing has yet, as when Android brings back a report's screen after stopping the app. */
    fun loadIfUnread() {
        if (stored.value == null) load()
    }

    /** Hides the reports at [times] until [confirmDelete] or [undoDelete]. */
    fun delete(times: Set<Long>) {
        deleting.update { it + times }
        undoable = times
    }

    fun undoDelete(times: Set<Long>) {
        deleting.update { it - times }
        if (undoable == times) undoable = emptySet()
    }

    /** Deletes the reports at [times] for good. */
    fun confirmDelete(times: Set<Long>) {
        if (undoable == times) undoable = emptySet()
        viewModelScope.launch {
            files.withLock {
                withContext(io) { log.delete(times) }
                stored.update { all -> all?.filterNot { it.time in times } }
            }
            deleting.update { it - times }
        }
    }

    override fun onCleared() {
        // Leaving the reports makes a deletion final, like the message that offered to undo it going away. At most ten
        // small files, deleted by name here as the scope that would do it in the background is already gone.
        val pending = deleting.value
        if (pending.isNotEmpty()) log.delete(pending)
    }
}
