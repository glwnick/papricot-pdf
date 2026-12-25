// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.settings

import android.app.ActivityManager
import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import eu.gn33.papricot.core.settings.Annotating
import eu.gn33.papricot.core.settings.Appearance
import eu.gn33.papricot.core.settings.Privacy
import eu.gn33.papricot.core.settings.ReadingOptions
import eu.gn33.papricot.core.settings.Settings
import eu.gn33.papricot.core.settings.SettingsRepository
import eu.gn33.papricot.core.settings.Theme
import eu.gn33.papricot.core.signing.CertificateStore
import eu.gn33.papricot.core.storage.CrashLog
import eu.gn33.papricot.core.storage.RecentDocuments
import eu.gn33.papricot.core.storage.SignatureVault
import eu.gn33.papricot.core.storage.recordProcessExits
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import javax.inject.Inject

/** How many things to sign with are saved. */
data class SigningCounts(val signatures: Int = 0, val certificates: Int = 0)

/** What the settings screen shows, once the settings are read. */
data class SettingsUiState(
    val appearance: Appearance,
    val reading: ReadingOptions,
    val historyOff: Boolean,
    val privacy: Privacy,
    val hasRecents: Boolean,
    /** Crash reports kept on the device. */
    val crashReports: Int,
    val annotating: Annotating = Annotating(),
    val formScripts: Boolean = true,
    /** Handwritten signatures and certificates saved on the device. */
    val signing: SigningCounts = SigningCounts(),
)

/** The settings screen's changes go straight to the settings; one that could not be stored is said with [notSaved]. */
@HiltViewModel
class SettingsViewModel internal constructor(
    private val settings: SettingsRepository,
    private val recents: Recents,
    private val crashReports: suspend () -> Int,
    private val io: CoroutineDispatcher,
    private val clearAllData: () -> Boolean = { false },
    private val signing: Flow<SigningCounts> = flowOf(SigningCounts()),
) : ViewModel() {
    @Inject
    constructor(
        settings: SettingsRepository,
        recents: RecentDocuments,
        crashLog: CrashLog,
        vault: SignatureVault,
        certificates: CertificateStore,
        @ApplicationContext context: Context,
    ) : this(
        settings,
        Recents.of(recents),
        {
            // Native crashes and the app not responding are written only once looked for, like the engine's crashes.
            crashLog.recordProcessExits(context)
            crashLog.count()
        },
        Dispatchers.IO,
        // Android deletes everything the app keeps and its access to files, then ends its processes.
        { context.getSystemService(ActivityManager::class.java).clearApplicationUserData() },
        combine(
            vault.count.onStart { val _ = vault.refresh() }.catch { emit(0) },
            certificates.count.onStart { certificates.refresh() }.catch { emit(0) },
            ::SigningCounts,
        ),
    )

    /** The recent files as the settings use them: whether there are any, and clearing them. */
    internal interface Recents {
        val any: Flow<Boolean>

        /** True if the list is gone. */
        suspend fun clear(): Boolean

        companion object {
            fun of(recents: RecentDocuments) = object : Recents {
                override val any = recents.all.map { it.isNotEmpty() }

                override suspend fun clear() = recents.clear()
            }
        }
    }

    private val reports = MutableStateFlow(0)

    val state: StateFlow<SettingsUiState?> = combine(
        settings.settings.catch { emit(Settings()) },
        recents.any,
        reports,
        signing.catch { emit(SigningCounts()) },
    ) { current, any, count, saved ->
        SettingsUiState(
            current.appearance,
            current.readingOptions,
            current.historyOff,
            Privacy(current.incognito, current.hideFromScreenshots),
            any,
            count,
            current.annotating,
            current.formScripts,
            saved,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_AFTER_MS), null)

    private val events = Channel<Unit>(Channel.CONFLATED)

    /** A change the user made that could not be stored, for the screen to say so. */
    val notSaved: Flow<Unit> = events.receiveAsFlow()

    init {
        refreshCrashReports()
    }

    /** Counts the crash reports again, as when coming back from them. */
    fun refreshCrashReports() {
        viewModelScope.launch { reports.value = withContext(io) { crashReports() } }
    }

    fun setTheme(theme: Theme) = change { settings.setTheme(theme) }

    fun setWallpaperColors(on: Boolean) = change { settings.setWallpaperColors(on) }

    fun setVolumeKeysTurnPages(on: Boolean) = change { settings.readingOptions.change { it.copy(volumeKeysTurnPages = on) } }

    fun setKeepScreenOn(on: Boolean) = change { settings.readingOptions.change { it.copy(keepScreenOn = on) } }

    fun setStylusOnly(on: Boolean) = change { settings.annotating.change { it.copy(stylusOnly = on) } }

    /** The author name of new annotations, without the spaces around it, cut at its longest. */
    fun setAuthor(name: String) = change { settings.annotating.change { it.copy(author = Annotating.cut(name.trim())) } }

    fun setFormScripts(on: Boolean) = change { settings.setFormScripts(on) }

    /** Turning history off deletes the list first, so nothing is kept from the moment the user asked. */
    fun setHistoryOff(off: Boolean) = change {
        if (off && !recents.clear()) throw IOException("The recent files could not be cleared")
        settings.setHistoryOff(off)
    }

    fun setIncognito(on: Boolean) = change { settings.setIncognito(on) }

    fun setHideFromScreenshots(hide: Boolean) = change { settings.setHideFromScreenshots(hide) }

    /** Deletes everything the app keeps; Android closes the app once it has. Said with [notSaved] if it could not. */
    fun deleteAllData() {
        viewModelScope.launch { if (!clearAllData()) events.send(Unit) }
    }

    fun clearRecents() = change {
        if (!recents.clear()) throw IOException("The recent files could not be cleared")
    }

    private fun change(block: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                block()
            } catch (@Suppress("SwallowedException") unwritable: IOException) {
                events.send(Unit)
            }
        }
    }

    private companion object {
        /** Keeps reading through a configuration change. */
        const val STOP_AFTER_MS = 5_000L
    }
}
