// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.model.FieldFlags
import eu.gn33.papricot.core.model.FormWidget
import eu.gn33.papricot.core.model.WidgetId
import eu.gn33.papricot.core.testing.engine.FormsDocument
import kotlinx.coroutines.test.runTest
import org.junit.Test

/** Going from field to field over the pages of a form (docs/adr/0052-field-navigation.md). */
class FormPagesTest {
    /** The pages read, in order. */
    private val reads = mutableListOf<Int>()

    private fun form(pages: Map<Int, List<FormWidget>>, count: Int = PAGES) =
        FormPages(count, pages.values.sumOf { page -> page.count { it.isFillable || it.isSignable } }) { page ->
            reads += page
            pages[page].orEmpty()
        }

    @Test
    fun nextGoesOnThePageAndThenToTheNextPageWithAField() = runTest {
        val form = form(mapOf(0 to listOf(field(1), field(2)), 3 to listOf(field(3))))
        assertThat(form.next(0, null, forward = true).id()).isEqualTo(0 to 1)
        assertThat(form.next(0, WidgetId(1), forward = true).id()).isEqualTo(0 to 2)
        assertThat(form.next(0, WidgetId(2), forward = true).id()).isEqualTo(3 to 3)
        assertThat(form.next(3, WidgetId(3), forward = true)).isNull()
    }

    @Test
    fun previousGoesToTheLastFieldOfThePageBefore() = runTest {
        val form = form(mapOf(0 to listOf(field(1), field(2)), 3 to listOf(field(3))))
        assertThat(form.next(3, WidgetId(3), forward = false).id()).isEqualTo(0 to 2)
        assertThat(form.next(0, WidgetId(1), forward = false)).isNull()
    }

    @Test
    fun readOnlyFieldsAreSkipped() = runTest {
        val fixed = field(2).copy(flags = FieldFlags(readOnly = true))
        val form = form(mapOf(0 to listOf(field(1), fixed, field(3))))
        assertThat(form.next(0, WidgetId(1), forward = true).id()).isEqualTo(0 to 3)
        assertThat(form.next(0, WidgetId(3), forward = false).id()).isEqualTo(0 to 1)
    }

    @Test
    fun signatureFieldsAreGoneToUntilTheyAreSigned() = runTest {
        val empty = FormsDocument.SIGNATURE.copy(id = WidgetId(2))
        val signed = FormsDocument.SIGNATURE.copy(id = WidgetId(3), isSigned = true)
        val form = form(mapOf(0 to listOf(field(1), empty, signed, field(4))))
        assertThat(form.next(0, WidgetId(1), forward = true).id()).isEqualTo(0 to 2)
        assertThat(form.next(0, WidgetId(2), forward = true).id()).isEqualTo(0 to 4)
    }

    @Test
    fun theEndOfAShortFormInALongDocumentIsFoundWithoutReadingTheRest() = runTest {
        val form = form(mapOf(0 to listOf(field(1))), count = 5_000)
        assertThat(form.next(0, WidgetId(1), forward = true)).isNull()
        assertThat(reads).containsExactly(0)
    }

    @Test
    fun aPageKnownToHaveNoFieldIsNotReadAgain() = runTest {
        val form = form(mapOf(0 to listOf(field(1)), 4 to listOf(field(2))))
        assertThat(form.next(0, WidgetId(1), forward = true).id()).isEqualTo(4 to 2)
        reads.clear()
        assertThat(form.next(4, WidgetId(2), forward = false).id()).isEqualTo(0 to 1)
        assertThat(reads).containsExactly(4, 0).inOrder()
    }

    @Test
    fun aFieldThatIsGoneGoesOnFromItsPage() = runTest {
        val form = form(mapOf(0 to listOf(field(1), field(2))))
        assertThat(form.next(0, WidgetId(9), forward = true).id()).isEqualTo(0 to 1)
        assertThat(form.field(0, WidgetId(9))).isNull()
        assertThat(form.field(0, WidgetId(2)).id()).isEqualTo(0 to 2)
    }

    private fun FieldAt?.id() = this?.let { it.page to it.widget.id.value }

    private fun field(id: Int) = FormsDocument.EMAIL.copy(id = WidgetId(id), name = "field $id")

    private companion object {
        const val PAGES = 6
    }
}
