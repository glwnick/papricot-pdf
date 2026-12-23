// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.settings

import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.settings.Annotating
import eu.gn33.papricot.core.settings.Appearance
import eu.gn33.papricot.core.settings.Privacy
import eu.gn33.papricot.core.settings.ReadingOptions
import eu.gn33.papricot.core.settings.SettingsRepository
import eu.gn33.papricot.core.settings.Theme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class SettingsViewModelTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() = Dispatchers.setMain(dispatcher)

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    /** Recent files in memory; [clearable] false makes clearing them fail, as with a database that cannot be written. */
    private class FakeRecents(any: Boolean) : SettingsViewModel.Recents {
        override val any = MutableStateFlow(any)
        var clearable = true

        override suspend fun clear(): Boolean {
            if (clearable) any.value = false
            return clearable
        }
    }

    private fun TestScope.settings() = SettingsRepository.create(File(folder.root, "settings.pb"), backgroundScope)

    private fun TestScope.viewModel(
        settings: SettingsRepository,
        recents: SettingsViewModel.Recents,
        clearAllData: () -> Boolean = { false },
        reports: () -> Int = { 0 },
    ) = SettingsViewModel(settings, recents, { reports() }, dispatcher, clearAllData).also {
        // The screen collects the state while it shows.
        backgroundScope.launch { it.state.collect {} }
    }

    // The settings file is read and written on DataStore's own threads, so the tests wait for what they expect rather than
    // advance the test clock.

    @Test
    fun theStateIsUnknownUntilReadThenShowsEverySetting() = runTest(dispatcher) {
        val viewModel = viewModel(settings(), FakeRecents(any = true), reports = { 3 })
        assertThat(viewModel.state.value).isNull()

        assertThat(viewModel.state.filterNotNull().first()).isEqualTo(
            SettingsUiState(Appearance(), ReadingOptions(), historyOff = false, Privacy(), hasRecents = true, crashReports = 3),
        )
    }

    @Test
    fun changesGoStraightToTheSettings() = runTest(dispatcher) {
        val settings = settings()
        val viewModel = viewModel(settings, FakeRecents(any = false))
        val appearance = Appearance(Theme.Dark, wallpaperColors = false)
        val reading = ReadingOptions(volumeKeysTurnPages = true, keepScreenOn = true)

        viewModel.setTheme(Theme.Dark)
        viewModel.setWallpaperColors(false)
        viewModel.setVolumeKeysTurnPages(true)
        viewModel.setKeepScreenOn(true)

        settings.settings.first { it.appearance == appearance && it.readingOptions == reading }
        viewModel.state.first { it?.appearance == appearance && it.reading == reading }
    }

    @Test
    fun formScriptsCanBeTurnedOff() = runTest(dispatcher) {
        val settings = settings()
        val viewModel = viewModel(settings, FakeRecents(any = false))
        assertThat(viewModel.state.first { it != null }!!.formScripts).isTrue()
        viewModel.setFormScripts(false)
        settings.settings.first { !it.formScripts }
        viewModel.state.first { it?.formScripts == false }
    }

    @Test
    fun theAnnotatingSettingsGoStraightToTheSettingsWithTheNameTrimmedAndCut() = runTest(dispatcher) {
        val settings = settings()
        val viewModel = viewModel(settings, FakeRecents(any = false))

        viewModel.setStylusOnly(true)
        viewModel.setAuthor("  Alex Doe \n")
        settings.annotating.annotating.first { it.stylusOnly && it.author == "Alex Doe" }
        viewModel.state.first { it?.annotating?.author == "Alex Doe" && it.annotating.stylusOnly }

        viewModel.setAuthor("x".repeat(Annotating.MAX_AUTHOR + 10))
        settings.annotating.annotating.first { it.author == "x".repeat(Annotating.MAX_AUTHOR) }
        // A blank name is no name.
        viewModel.setAuthor("   ")
        settings.annotating.annotating.first { it.author.isEmpty() }
    }

    @Test
    fun turningHistoryOffClearsTheRecentFilesFirst() = runTest(dispatcher) {
        val settings = settings()
        val recents = FakeRecents(any = true)
        val viewModel = viewModel(settings, recents)
        viewModel.state.first { it?.hasRecents == true }

        viewModel.setHistoryOff(true)

        settings.settings.first { it.historyOff }
        assertThat(recents.any.value).isFalse()
        viewModel.state.first { it?.historyOff == true && !it.hasRecents }
    }

    @Test
    fun historyStaysOnWhenTheRecentFilesCannotBeClearedAndTheScreenSaysSo() = runTest(dispatcher) {
        val settings = settings()
        val recents = FakeRecents(any = true).apply { clearable = false }
        val viewModel = viewModel(settings, recents)

        viewModel.setHistoryOff(true)
        viewModel.notSaved.first()
        assertThat(settings.settings.first().historyOff).isFalse()

        viewModel.clearRecents()
        viewModel.notSaved.first()
        assertThat(recents.any.value).isTrue()
    }

    @Test
    fun clearingTheRecentFilesLeavesHistoryOn() = runTest(dispatcher) {
        val settings = settings()
        val recents = FakeRecents(any = true)
        val viewModel = viewModel(settings, recents)

        viewModel.clearRecents()

        viewModel.state.first { it?.hasRecents == false }
        assertThat(settings.settings.first().historyOff).isFalse()
    }

    @Test
    fun thePrivacySwitchesGoStraightToTheSettings() = runTest(dispatcher) {
        val settings = settings()
        val viewModel = viewModel(settings, FakeRecents(any = true))

        viewModel.setIncognito(true)
        viewModel.setHideFromScreenshots(true)

        val both = Privacy(incognito = true, hideFromScreenshots = true)
        settings.privacy.first { it == both }
        viewModel.state.first { it?.privacy == both }
        // Incognito keeps the recent files and history as they were.
        assertThat(viewModel.state.value!!.hasRecents).isTrue()
        assertThat(viewModel.state.value!!.historyOff).isFalse()
    }

    @Test
    fun deletingAllDataAsksAndroidAndSaysSoWhenItCannot() = runTest(dispatcher) {
        var asked = 0
        val viewModel = viewModel(settings(), FakeRecents(any = true), clearAllData = { asked++ > 0 })

        viewModel.deleteAllData()
        viewModel.notSaved.first()
        viewModel.deleteAllData()
        dispatcher.scheduler.advanceUntilIdle()

        assertThat(asked).isEqualTo(2)
    }

    @Test
    fun theCrashReportsAreCountedAgainWhenAsked() = runTest(dispatcher) {
        var reports = 0
        val viewModel = viewModel(settings(), FakeRecents(any = false), reports = { reports })
        viewModel.state.first { it?.crashReports == 0 }

        reports = 2
        viewModel.refreshCrashReports()

        viewModel.state.first { it?.crashReports == 2 }
    }
}
