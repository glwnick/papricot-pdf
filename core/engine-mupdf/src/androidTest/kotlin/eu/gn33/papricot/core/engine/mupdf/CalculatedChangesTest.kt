// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.engine.api.ByteArraySource
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.EditResult
import eu.gn33.papricot.core.engine.api.FormScripts
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.WidgetId
import eu.gn33.papricot.core.testing.engine.StressDocuments
import eu.gn33.papricot.core.testing.engine.openOrFail
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * What the engine says a fill changed, fill after fill (docs/adr/0056-form-performance.md): it compares the form with a
 * reading kept from the fill before, which undo, or a fill without scripts, makes out of date. The form's last field, on
 * its second page, is the total of those on the first.
 */
@RunWith(AndroidJUnit4::class)
class CalculatedChangesTest {
    private val file = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "calculated.pdf")
    private lateinit var fields: List<List<Int>>

    @Before
    fun writeTheForm() {
        fields = StressDocuments.form(file, pages = 2)
    }

    @After
    fun deleteTheForm() {
        file.delete()
    }

    @Test
    fun aTotalIsAmongTheChangesOfEachFillThatChangesIt() = runTest {
        open { session ->
            assertThat(changedBy(session.fill(FIRST, 0, "2"))).containsExactly(FIRST, 1, SECOND, 1)
            assertThat(changedBy(session.fill(FIRST, 1, "3"))).containsExactly(FIRST, 1, SECOND, 1)
            assertThat(session.total()).isEqualTo("5")
        }
    }

    @Test
    fun theSameValueFilledInAgainAfterAnUndoChangesTheTotalAgain() = runTest {
        open { session ->
            session.fill(FIRST, 0, "2")
            session.undo()
            assertThat(session.total()).isEmpty()
            assertThat(changedBy(session.fill(FIRST, 0, "2"))).containsExactly(FIRST, 1, SECOND, 1)
            assertThat(session.total()).isEqualTo("2")
        }
    }

    @Test
    fun aFillWithoutScriptsInBetweenIsNotTakenForTheNextFillsChange() = runTest {
        open { session ->
            session.fill(FIRST, 0, "2")
            session.fill(FIRST, 1, "3", FormScripts.Off)
            assertThat(session.total()).isEqualTo("2")
            assertThat(changedBy(session.fill(FIRST, 2, "4"))).containsExactly(FIRST, 1, SECOND, 1)
            assertThat(session.total()).isEqualTo("9")
        }
    }

    @Test
    fun aFillThatLeavesTheTotalAsItIsChangesItsOwnFieldOnly() = runTest {
        open { session ->
            session.fill(FIRST, 0, "2")
            assertThat(changedBy(session.fill(SECOND, 0, "7"))).containsExactly(SECOND, 1)
            assertThat(changedBy(session.fill(SECOND, 1, "8"))).containsExactly(SECOND, 1)
        }
    }

    private suspend fun open(test: suspend (DocumentSession) -> Unit) =
        MuPdfDocumentEngine().openOrFail(ByteArraySource("calculated.pdf", file.readBytes())).use { test(it) }

    private suspend fun DocumentSession.fill(page: Int, field: Int, value: String, scripts: FormScripts = FormScripts.On()): EditResult =
        edit(DocumentEdit.FillField(PageIndex(page), WidgetId(fields[page][field]), value), scripts)

    private suspend fun DocumentSession.total(): String =
        formWidgets(PageIndex(SECOND)).single { it.id == WidgetId(fields[SECOND].last()) }.value

    /** How many areas of each page [result] says changed. */
    private fun changedBy(result: EditResult): Map<Int, Int> = result.changes.associate { it.page.value to it.areas.size }

    private companion object {
        const val FIRST = 0
        const val SECOND = 1
    }
}
