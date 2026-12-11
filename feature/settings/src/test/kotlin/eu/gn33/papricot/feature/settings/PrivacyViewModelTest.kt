// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.settings

import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.settings.Privacy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.io.IOException

/** The privacy settings the activity applies: unknown until read, the shipped ones if unreadable, and incognito's way out. */
@OptIn(ExperimentalCoroutinesApi::class)
class PrivacyViewModelTest {
    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() = Dispatchers.setMain(dispatcher)

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun followsTheSettingsOnceReadAndTurnsIncognitoOff() = runTest(dispatcher) {
        val stored = MutableStateFlow(Privacy(incognito = true, hideFromScreenshots = true))
        val viewModel = PrivacyViewModel(stored) { on -> stored.value = stored.value.copy(incognito = on) }
        assertThat(viewModel.privacy.value).isNull()

        advanceUntilIdle()
        assertThat(viewModel.privacy.value).isEqualTo(Privacy(incognito = true, hideFromScreenshots = true))

        viewModel.turnOffIncognito()
        advanceUntilIdle()
        assertThat(viewModel.privacy.value).isEqualTo(Privacy(incognito = false, hideFromScreenshots = true))
    }

    @Test
    fun unreadableSettingsLeaveTheShippedOnesAndAFailedChangeChangesNothing() = runTest(dispatcher) {
        val viewModel = PrivacyViewModel(flow { throw IOException("Unreadable") }) { throw IOException("Unwritable") }

        viewModel.turnOffIncognito()
        advanceUntilIdle()

        assertThat(viewModel.privacy.value).isEqualTo(Privacy())
    }
}
