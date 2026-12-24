// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.engine.api.DocumentDamagedException
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.OpenResult
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.testing.engine.FakeDocumentEngine
import eu.gn33.papricot.core.testing.engine.FormsDocument
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Test

class MissingFieldsCheckTest {
    private val opened: DocumentSession =
        runBlocking { FakeDocumentEngine().open(FormsDocument.fake.asSource("forms.pdf")) as OpenResult.Opened }.session

    /** What the engine counts; throws if null. */
    private var missing: Int? = 2

    private val session = object : DocumentSession by opened {
        override suspend fun countMissingFields(): Int = missing ?: throw DocumentDamagedException(null)
    }
    private val prompts = ChangesPrompts()
    private val check = MissingFieldsCheck(session, prompts, Mutex())

    @After
    fun close() = opened.close()

    @Test
    fun aFormTheReaderDidNotFillInIsSavedAsItIs() = runTest {
        assertThat(check.saveWaits(copy = false)).isFalse()
        check.made(DocumentEdit.FlattenAllAnnotations)
        assertThat(check.saveWaits(copy = false)).isFalse()
        assertThat(prompts.current).isNull()
    }

    @Test
    fun savingAnywayIsAskedAgainOnlyOnceMoreWasFilledInOrIsMissing() = runTest {
        check.made(FILL)
        assertThat(check.saveWaits(copy = true)).isTrue()
        val told = ChangesPrompt.Missing(2, copy = true)
        assertThat(prompts.current).isEqualTo(told)
        check.accept(told)
        assertThat(prompts.current).isNull()
        assertThat(check.saveWaits(copy = true)).isFalse()

        // Undoing took a value away.
        missing = 3
        assertThat(check.saveWaits(copy = false)).isTrue()
        check.accept(ChangesPrompt.Missing(3, copy = false))

        missing = 1
        assertThat(check.saveWaits(copy = false)).isFalse()
        check.made(FILL)
        assertThat(check.saveWaits(copy = false)).isTrue()
        missing = 0
        assertThat(check.saveWaits(copy = false)).isFalse()
    }

    @Test
    fun aFormTheReaderResetIsSavedEmptyUnlessTheResetIsTakenBack() = runTest {
        check.made(FILL)
        check.made(DocumentEdit.ResetForm)
        assertThat(check.saveWaits(copy = false)).isFalse()
        check.stepped()
        assertThat(check.saveWaits(copy = false)).isTrue()
    }

    @Test
    fun aReaderWhoWasLeavingStillLeavesAfterSavingAnyway() = runTest {
        var left = false
        prompts.leave { left = true }
        check.made(FILL)
        assertThat(check.saveWaits(copy = false)).isTrue()
        check.accept(prompts.current as ChangesPrompt.Missing)
        assertThat(prompts.current).isEqualTo(ChangesPrompt.Leaving)
        prompts.settled()
        assertThat(left).isTrue()
    }

    @Test
    fun aDocumentTooDamagedToCountIsSaved() = runTest {
        check.made(FILL)
        missing = null
        assertThat(check.saveWaits(copy = false)).isFalse()
    }

    private companion object {
        val FILL = DocumentEdit.FillField(PageIndex(0), FormsDocument.NAME.id, "Sam")
    }
}
