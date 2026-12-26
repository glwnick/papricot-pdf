// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.compose.runtime.snapshots.Snapshot
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.OpenResult
import eu.gn33.papricot.core.model.FormWidget
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.testing.engine.FakeDocument
import eu.gn33.papricot.core.testing.engine.FakeDocumentEngine
import eu.gn33.papricot.core.testing.engine.FakePage
import eu.gn33.papricot.core.testing.engine.FormsDocument
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Test

/** The list of a form's fields (docs/adr/0052-field-navigation.md). */
@OptIn(ExperimentalCoroutinesApi::class)
class DocumentFieldListTest {
    @Test
    fun eachFillableFieldHasOneRowWhereverItIsShown() = runTest {
        val session = (FakeDocumentEngine().open(FormsDocument.fake.asSource()) as OpenResult.Opened).session
        val list = DocumentFieldList(session, this, untilIdle = {}, PageVersions()) {}
        list.open(page = 1)
        advanceUntilIdle()
        assertThat(list.isRead).isTrue()
        // "color" has three buttons and "name" a widget on each page; "id" is read-only. A field to sign is one to go to.
        assertThat(list.rows.map { it.name }).containsExactly(
            "name", "code", "notes", "pin", "email", "amount", "born", "city", "agree", "news", "color", "country", "size", "Signature",
            "toppings", "plan", "up", "since", "renewal",
        ).inOrder()
        assertThat(list.rows.first().page).isEqualTo(0)
        list.close()
        session.close()
    }

    @Test
    fun aRowSaysWhatItsFieldHoldsAsThePageShowsIt() {
        assertThat(rowOf(FormsDocument.COUNTRY).holds).isEqualTo("Germany")
        assertThat(rowOf(FormsDocument.TOPPINGS).holds).isEqualTo("Olives, Onions")
        assertThat(rowOf(FormsDocument.NEWS).isFilled).isTrue()
        assertThat(rowOf(FormsDocument.AGREE).isFilled).isFalse()
        // Any button of a group tells whether one of them is on.
        assertThat(rowOf(FormsDocument.RED).isFilled).isTrue()
        assertThat(rowOf(FormsDocument.BASIC).isFilled).isFalse()
    }

    @Test
    fun aPasswordIsFilledInButNeverKept() {
        val row = rowOf(FormsDocument.PIN.copy(value = "4711"))
        assertThat(row.isFilled).isTrue()
        assertThat(row.toString()).doesNotContain("4711")
    }

    @Test
    fun aRequiredFieldIsMissingUntilItIsFilledIn() = runTest {
        val document = FakeDocument(listOf(FakePage(widgets = listOf(FormsDocument.EMAIL, FormsDocument.CITY))))
        val session = (FakeDocumentEngine().open(document.asSource()) as OpenResult.Opened).session
        val versions = PageVersions()
        val list = DocumentFieldList(session, this, untilIdle = {}, versions) {}
        list.open()
        advanceUntilIdle()
        assertThat(list.rows.filter { it.isMissing }.map { it.name }).containsExactly("email")
        val _ = session.edit(DocumentEdit.FillField(PageIndex(0), FormsDocument.EMAIL.id, "dana@example.org"))
        versions.changed(listOf(0), step = 1)
        Snapshot.sendApplyNotifications()
        advanceUntilIdle()
        assertThat(list.rows.filter { it.isMissing }).isEmpty()
        list.close()
        session.close()
    }

    @Test
    fun oncePagesMoveItIsReadAnew() = runTest {
        val document = FakeDocument(listOf(FakePage(widgets = listOf(FormsDocument.EMAIL)), FakePage(widgets = listOf(FormsDocument.CITY))))
        val session = (FakeDocumentEngine().open(document.asSource()) as OpenResult.Opened).session
        val versions = PageVersions()
        val list = DocumentFieldList(session, this, untilIdle = {}, versions) {}
        list.open()
        advanceUntilIdle()
        val _ = session.edit(DocumentEdit.MovePages(listOf(PageIndex(1)), before = 0))
        versions.changed(emptyList(), step = 1)
        list.forgetPages()
        Snapshot.sendApplyNotifications()
        advanceUntilIdle()
        assertThat(list.rows.map { it.page to it.name }).containsExactly(0 to "city", 1 to "email").inOrder()
        assertThat(list.isRead).isTrue()
        list.close()
        session.close()
    }

    @Test
    fun aFieldWithoutALabelIsCalledByTheLastPartOfItsName() {
        assertThat(FieldSpeech.shortName("topmostSubform[0].Page1[0].f1_01[0]")).isEqualTo("f1_01")
        assertThat(FieldSpeech.shortName("form.child.2")).isEqualTo("child.2")
        assertThat(FieldSpeech.shortName("Full name")).isEqualTo("Full name")
        assertThat(FieldSpeech.shortName("")).isEmpty()
    }

    private fun rowOf(widget: FormWidget) = ListedField.of(0, widget)
}
