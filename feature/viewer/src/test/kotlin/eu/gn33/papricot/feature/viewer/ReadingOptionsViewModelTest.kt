// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.settings.OrientationLock
import eu.gn33.papricot.core.settings.ReadingOptions
import eu.gn33.papricot.core.settings.ReadingOptionsStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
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

@OptIn(ExperimentalCoroutinesApi::class)
class ReadingOptionsViewModelTest {
    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() = Dispatchers.setMain(dispatcher)

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun theStoredOptionsAreReadAndTheReadersChoiceIsKept() = runTest(dispatcher) {
        val store = ReadingOptionsStore.InMemory(ReadingOptions(keepScreenOn = true))
        val viewModel = ReadingOptionsViewModel(store)
        advanceUntilIdle()
        assertThat(viewModel.options.value).isEqualTo(ReadingOptions(keepScreenOn = true))

        val chosen = ReadingOptions(volumeKeysTurnPages = true, orientationLock = OrientationLock.Landscape)
        viewModel.change { chosen }
        advanceUntilIdle()
        assertThat(store.options.value).isEqualTo(chosen)
        assertThat(viewModel.options.value).isEqualTo(chosen)
    }

    @Test
    fun settingsThatCannotBeReadOrWrittenLeaveTheDefaults() = runTest(dispatcher) {
        val viewModel = ReadingOptionsViewModel(
            object : ReadingOptionsStore {
                override val options: Flow<ReadingOptions> = flow { throw IOException("The settings file cannot be read") }

                override suspend fun change(change: (ReadingOptions) -> ReadingOptions) =
                    throw IOException("The settings file cannot be written")
            },
        )
        advanceUntilIdle()
        assertThat(viewModel.options.value).isEqualTo(ReadingOptions())
        viewModel.change { it.copy(keepScreenOn = true) }
        advanceUntilIdle()
        assertThat(viewModel.options.value).isEqualTo(ReadingOptions())
    }
}
