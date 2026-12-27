// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.settings

import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.engine.api.ByteArraySource
import eu.gn33.papricot.core.engine.api.DocumentSource
import eu.gn33.papricot.core.engine.api.EngineDiedException
import eu.gn33.papricot.core.engine.api.FontReading
import eu.gn33.papricot.core.model.FontDetails
import eu.gn33.papricot.core.storage.FontAdded
import eu.gn33.papricot.core.storage.ImportedFonts
import eu.gn33.papricot.core.testing.engine.FakeFontReader
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class FontsViewModelTest {
    @get:Rule
    val temporary = TemporaryFolder()

    private val dispatcher = StandardTestDispatcher()
    private val reader = FakeFontReader()

    @Before
    fun setUp() = Dispatchers.setMain(dispatcher)

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun viewModel() = FontsViewModel(ImportedFonts(File(temporary.root, "fonts"), reader, dispatcher)) { error("Not asked") }

    private fun file(bytes: ByteArray): suspend () -> DocumentSource = { ByteArraySource("a.ttf", bytes) }

    @Test
    fun eachFileIsAddedOrRefusedForItsOwnReason() = runTest(dispatcher) {
        val viewModel = viewModel()
        val files = listOf(
            file(FakeFontReader.fileOf(SANS)),
            file("no font".encodeToByteArray()),
            suspend { throw IOException("Gone") },
            suspend { throw SecurityException("Not lent") },
            file(FakeFontReader.fileOf(SANS)),
        )
        viewModel.addFrom(files)
        assertThat(viewModel.busy.value).isTrue()
        advanceUntilIdle()
        assertThat(viewModel.busy.value).isFalse()

        val font = viewModel.fonts.value!!.single()
        assertThat(font.details).isEqualTo(SANS)
        assertThat(viewModel.events.first()).isEqualTo(
            FontsEvent.Added(
                listOf(
                    FontAdded.Kept(font, isNew = true),
                    FontAdded.Refused(FontReading.NoFont),
                    FontAdded.Refused(FontReading.ReadError),
                    FontAdded.Refused(FontReading.ReadError),
                    FontAdded.Kept(font, isNew = false),
                )
            )
        )
    }

    @Test
    fun aFontThatEndsTheEngineIsRefused() = runTest(dispatcher) {
        reader.failure = EngineDiedException(null)
        val viewModel = viewModel()
        viewModel.addFrom(listOf(file(FakeFontReader.fileOf(SANS))))
        advanceUntilIdle()
        assertThat(viewModel.events.first()).isEqualTo(FontsEvent.Added(listOf(FontAdded.Refused(FontReading.NoFont))))
        assertThat(viewModel.fonts.value).isEmpty()
    }

    @Test
    fun aRemovedFontCanBePutBack() = runTest(dispatcher) {
        val viewModel = viewModel()
        viewModel.addFrom(listOf(file(FakeFontReader.fileOf(SANS))))
        advanceUntilIdle()
        val _ = viewModel.events.first()
        val font = viewModel.fonts.value!!.single()

        val _ = viewModel.remove(font)
        advanceUntilIdle()
        assertThat(viewModel.fonts.value).isEmpty()
        assertThat(viewModel.events.first()).isEqualTo(FontsEvent.Removed(font))
        val _ = viewModel.putBack(font)
        advanceUntilIdle()
        assertThat(viewModel.fonts.value).containsExactly(font)
    }

    /** As with two taps in quick succession. */
    @Test
    fun removingAFontTwiceIsRemovingItOnce() = runTest(dispatcher) {
        val viewModel = viewModel()
        viewModel.addFrom(listOf(file(FakeFontReader.fileOf(SANS))))
        advanceUntilIdle()
        val font = viewModel.fonts.value!!.single()
        val _ = viewModel.remove(font)
        val _ = viewModel.remove(font)
        advanceUntilIdle()
        val said = viewModel.events.take(2).toList()
        assertThat(said.last()).isEqualTo(FontsEvent.Removed(font))
        assertThat(withTimeoutOrNull(1_000) { viewModel.events.first() }).isNull()
    }

    @Test
    fun whatCannotBeStoredIsSaid() = runTest(dispatcher) {
        File(temporary.root, "fonts").writeText("in its place")
        val viewModel = viewModel()
        viewModel.addFrom(listOf(file(FakeFontReader.fileOf(SANS))))
        advanceUntilIdle()
        assertThat(viewModel.events.first()).isEqualTo(FontsEvent.NotSaved)
        assertThat(viewModel.busy.value).isFalse()
    }

    @Test
    fun filesPickedWhileOthersAreReadAreLeft() = runTest(dispatcher) {
        val viewModel = viewModel()
        val slow = CompletableDeferred<DocumentSource>()
        viewModel.addFrom(listOf(suspend { slow.await() }))
        viewModel.addFrom(listOf(file(FakeFontReader.fileOf(SERIF))))
        slow.complete(ByteArraySource("a.ttf", FakeFontReader.fileOf(SANS)))
        advanceUntilIdle()
        assertThat(viewModel.fonts.value!!.map { it.details }).containsExactly(SANS)
    }

    private companion object {
        val SANS = FontDetails("Sans", "Bold", bold = true)
        val SERIF = FontDetails("Serif", "Regular")
    }
}
