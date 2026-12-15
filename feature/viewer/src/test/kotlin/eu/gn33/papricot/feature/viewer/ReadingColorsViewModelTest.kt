// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.settings.ReadingColors
import eu.gn33.papricot.core.settings.ReadingColorsStore
import eu.gn33.papricot.core.settings.ReadingMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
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
class ReadingColorsViewModelTest {
    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() = Dispatchers.setMain(dispatcher)

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun theColorsAreUnknownUntilReadAndTheReadersChoiceIsKept() = runTest(dispatcher) {
        val stored = MutableSharedFlow<ReadingColors>(replay = 1)
        val viewModel = ReadingColorsViewModel(
            object : ReadingColorsStore {
                override val colors: Flow<ReadingColors> = stored

                override suspend fun change(change: (ReadingColors) -> ReadingColors) = stored.emit(
                    change(stored.replayCache.lastOrNull() ?: ReadingColors())
                )
            },
        )
        advanceUntilIdle()
        // A document waits for them, so its first page is drawn in them.
        assertThat(viewModel.colors.value).isNull()

        stored.emit(ReadingColors(ReadingMode.Night))
        advanceUntilIdle()
        assertThat(viewModel.colors.value).isEqualTo(ReadingColors(ReadingMode.Night))

        viewModel.choose { it.copy(mode = ReadingMode.Sepia) }
        advanceUntilIdle()
        assertThat(stored.replayCache).containsExactly(ReadingColors(ReadingMode.Sepia))
        assertThat(viewModel.colors.value).isEqualTo(ReadingColors(ReadingMode.Sepia))
    }

    @Test
    fun settingsThatCannotBeReadOrWrittenLeaveTheDocumentsOwnColors() = runTest(dispatcher) {
        val viewModel = ReadingColorsViewModel(
            object : ReadingColorsStore {
                override val colors: Flow<ReadingColors> = flow { throw IOException("The settings file cannot be read") }

                override suspend fun change(change: (ReadingColors) -> ReadingColors) = throw IOException(
                    "The settings file cannot be written"
                )
            },
        )
        advanceUntilIdle()
        assertThat(viewModel.colors.value).isEqualTo(ReadingColors())
        // A choice that cannot be kept changes nothing, and fails nothing.
        viewModel.choose { it.copy(mode = ReadingMode.Night) }
        advanceUntilIdle()
        assertThat(viewModel.colors.value).isEqualTo(ReadingColors())
    }
}
