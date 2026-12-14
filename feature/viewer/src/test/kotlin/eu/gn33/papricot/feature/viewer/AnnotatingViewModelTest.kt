// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.settings.Annotating
import eu.gn33.papricot.core.settings.AnnotatingStore
import eu.gn33.papricot.core.settings.AnnotatingTool
import eu.gn33.papricot.core.settings.ToolStyle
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
class AnnotatingViewModelTest {
    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() = Dispatchers.setMain(dispatcher)

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun theStoredSettingsAreReadAndChangesBuildOnEachOther() = runTest(dispatcher) {
        val store = AnnotatingStore.InMemory(Annotating(author = "Alex"))
        val viewModel = AnnotatingViewModel(store)
        advanceUntilIdle()
        assertThat(viewModel.annotating.value).isEqualTo(Annotating(author = "Alex"))

        val red = ToolStyle(color = 0xD32F2F, width = 4f, opacity = 0.75f)
        viewModel.change { it.copy(stylusOnly = true) }
        viewModel.change { it.copy(styles = it.styles + (AnnotatingTool.Pen to red)) }
        advanceUntilIdle()
        val expected = Annotating(stylusOnly = true, author = "Alex", styles = mapOf(AnnotatingTool.Pen to red))
        assertThat(store.annotating.value).isEqualTo(expected)
        assertThat(viewModel.annotating.value).isEqualTo(expected)
        assertThat(viewModel.annotating.value.styleOf(AnnotatingTool.Highlighter)).isEqualTo(AnnotatingTool.Highlighter.shipped)
    }

    @Test
    fun settingsThatCannotBeReadOrWrittenLeaveTheShippedOnes() = runTest(dispatcher) {
        val viewModel = AnnotatingViewModel(
            object : AnnotatingStore {
                override val annotating: Flow<Annotating> = flow { throw IOException("The settings file cannot be read") }

                override suspend fun change(change: (Annotating) -> Annotating) =
                    throw IOException("The settings file cannot be written")
            },
        )
        advanceUntilIdle()
        assertThat(viewModel.annotating.value).isEqualTo(Annotating())
        viewModel.change { it.copy(stylusOnly = true) }
        advanceUntilIdle()
        assertThat(viewModel.annotating.value).isEqualTo(Annotating())
    }
}
