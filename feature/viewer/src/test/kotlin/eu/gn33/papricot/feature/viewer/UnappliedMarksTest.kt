// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.engine.api.DocumentDamagedException
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.DocumentEdit.RedactionArea
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.PendingRedactions
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.testing.engine.FakeDocument
import eu.gn33.papricot.core.testing.engine.FakeDocumentEngine
import eu.gn33.papricot.core.testing.engine.FakePage
import eu.gn33.papricot.core.testing.engine.openOrFail
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Test

/** Telling the reader of marks for redaction that hide nothing yet (docs/adr/0080-redaction.md). */
@OptIn(ExperimentalCoroutinesApi::class)
class UnappliedMarksTest {
    private val opened = runBlocking { FakeDocumentEngine().openOrFail(FakeDocument(listOf(FakePage())).asSource()) }

    /** How many marks the engine counts; throws if null. */
    private var count: Int? = 2

    private val session = object : DocumentSession by opened {
        override suspend fun pendingRedactions(withTitles: Boolean): PendingRedactions {
            // Before a save, only their number is asked for, which takes no reading of pages.
            assertThat(withTitles).isFalse()
            return PendingRedactions(count ?: throw DocumentDamagedException(null), 1, 0)
        }
    }
    private val prompts = ChangesPrompts()
    private val turns = Mutex()
    private val marks = UnappliedMarks(session, prompts, turns)
    private var left = 0

    @After
    fun close() = opened.close()

    /** The engine may still be ending a save the reader stopped, and what they chose instead has to show at once. */
    @Test
    fun marksOnceCountedAreNotWaitedForUntilSomethingChanges() = runTest {
        count = 0
        assertThat(marks.waits { left++ }).isFalse()
        turns.lock()
        val again = async { marks.waits { left++ } }
        runCurrent()
        assertThat(again.isCompleted).isTrue()

        // An edit waits for its turn, and what is asked after it counts what it marks.
        val edit = async { marks.changing { count = 1 } }
        runCurrent()
        val after = async { marks.waits { left++ } }
        runCurrent()
        assertThat(after.isCompleted).isFalse()
        turns.unlock()
        edit.await()
        assertThat(after.await()).isTrue()
    }

    @Test
    fun savingAnywayIsAskedAgainOnlyOnceMoreWasMarked() = runTest {
        assertThat(marks.saveWaits(copy = true)).isTrue()
        val told = ChangesPrompt.Marks(2, copy = true)
        assertThat(prompts.current).isEqualTo(told)
        marks.accept(told)
        assertThat(prompts.current).isNull()
        assertThat(marks.saveWaits(copy = false)).isFalse()

        marks.made(DocumentEdit.FlattenAllAnnotations)
        assertThat(marks.saveWaits(copy = false)).isFalse()
        marks.made(DocumentEdit.MarkForRedaction(listOf(RedactionArea(PageIndex(0)))))
        assertThat(marks.saveWaits(copy = false)).isTrue()
        marks.changing { count = 0 }
        assertThat(marks.saveWaits(copy = false)).isFalse()
    }

    @Test
    fun whatLeavesTheAppWaitsForTheReader() = runTest {
        assertThat(marks.waits { left++ }).isTrue()
        assertThat(marks.asking?.count).isEqualTo(2)
        marks.dismiss()
        assertThat(marks.asking).isNull()
        marks.accept()
        assertThat(left).isEqualTo(0)

        assertThat(marks.waits { left++ }).isTrue()
        marks.accept()
        assertThat(left).isEqualTo(1)
        // Now it is up to the caller.
        assertThat(marks.waits { left++ }).isFalse()
        assertThat(left).isEqualTo(1)
    }

    /** What it would do is of a screen that is gone, and Android refuses it. */
    @Test
    fun nothingGoesOnOnceTheScreenThatAskedIsGone() = runTest {
        count = 0
        turns.lock()
        val waits = async { marks.waits { left++ } }
        runCurrent()
        marks.dismiss()
        turns.unlock()
        assertThat(waits.await()).isTrue()
        assertThat(marks.asking).isNull()
    }

    @Test
    fun aDocumentTooDamagedToCountIsSaved() = runTest {
        count = null
        assertThat(marks.saveWaits(copy = false)).isFalse()
    }
}
