// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer.canvas

import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.IntRect
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.model.FieldFlags
import eu.gn33.papricot.core.model.FieldKind
import eu.gn33.papricot.core.model.FormWidget
import eu.gn33.papricot.core.model.Rect
import eu.gn33.papricot.core.model.TextFormat
import eu.gn33.papricot.core.model.WidgetId
import kotlinx.coroutines.test.runTest
import org.junit.Test

class PageFieldsTest {
    @Test
    fun touchAreasFarApartStayAsTheyAre() {
        val shown = listOf(IntRect(0, 0, 10, 10), IntRect(100, 0, 110, 10))
        val areas = listOf(IntRect(-5, -5, 15, 15), IntRect(95, -5, 115, 15))
        assertThat(apart(shown, areas)).isEqualTo(areas)
    }

    @Test
    fun fieldsSideBySideSplitTheRoomBetweenThemInTheMiddle() {
        val shown = listOf(IntRect(0, 0, 10, 10), IntRect(20, 0, 30, 10))
        val areas = listOf(IntRect(-10, -10, 20, 20), IntRect(10, -10, 40, 20))
        assertThat(apart(shown, areas)).containsExactly(IntRect(-10, -10, 15, 20), IntRect(15, -10, 40, 20)).inOrder()
        // Whichever comes first.
        assertThat(apart(shown.reversed(), areas.reversed())).containsExactly(IntRect(15, -10, 40, 20), IntRect(-10, -10, 15, 20)).inOrder()
    }

    @Test
    fun fieldsOneAboveTheOtherSplitTheRoomBetweenThemInTheMiddle() {
        val shown = listOf(IntRect(0, 0, 100, 10), IntRect(0, 30, 100, 40))
        val areas = listOf(IntRect(0, -10, 100, 30), IntRect(0, 15, 100, 55))
        assertThat(apart(shown, areas)).containsExactly(IntRect(0, -10, 100, 20), IntRect(0, 20, 100, 55)).inOrder()
    }

    @Test
    fun theSplitGoesAlongTheSideTheFieldsAreFurthestApart() {
        // Diagonal neighbors, further apart down than across.
        val shown = listOf(IntRect(0, 0, 10, 10), IntRect(14, 30, 24, 40))
        val areas = listOf(IntRect(-10, -10, 20, 25), IntRect(4, 20, 34, 50))
        assertThat(apart(shown, areas)).containsExactly(IntRect(-10, -10, 20, 20), IntRect(4, 20, 34, 50)).inOrder()
    }

    @Test
    fun fieldsThatOverlapKeepTheirAreas() {
        val shown = listOf(IntRect(0, 0, 10, 10), IntRect(5, 5, 15, 15))
        val areas = listOf(IntRect(-5, -5, 15, 15), IntRect(0, 0, 20, 20))
        assertThat(apart(shown, areas)).isEqualTo(areas)
    }

    @Test
    fun fieldsAreReadOnlyForPagesNotReadOrChanged() = runTest {
        val reads = mutableListOf<Int>()
        val fields = DocumentFields { page ->
            reads += page
            listOf(widget(page))
        }
        val versions = mutableMapOf(0 to 1, 1 to 1)
        fields.load(listOf(0, 1)) { versions.getValue(it) }
        fields.load(listOf(0, 1)) { versions.getValue(it) }
        assertThat(reads).containsExactly(0, 1).inOrder()
        versions[1] = 2
        fields.load(listOf(0, 1)) { versions.getValue(it) }
        assertThat(reads).containsExactly(0, 1, 1).inOrder()
        assertThat(fields.widget(1, WidgetId(2))).isEqualTo(widget(1))
    }

    @Test
    fun pagesNoLongerOnScreenAreLetGoAndReadAgainWhenTheyCome() = runTest {
        val reads = mutableListOf<Int>()
        val fields = DocumentFields { page ->
            reads += page
            listOf(widget(page))
        }
        fields.load(listOf(0)) { 1 }
        fields.load(listOf(1)) { 1 }
        assertThat(fields.ofPages.keys).containsExactly(1)
        fields.load(listOf(0)) { 1 }
        assertThat(reads).containsExactly(0, 1, 0).inOrder()
    }

    @Test
    fun aPageReadAgainAfterAFillLeavesTheOtherPagesAsTheyAre() = runTest {
        val reads = mutableListOf<Int>()
        val fields = DocumentFields { page ->
            reads += page
            listOf(widget(page))
        }
        fields.load(listOf(0, 1)) { 1 }
        fields.reload(1, version = 2)
        fields.reload(1, version = 2)
        assertThat(fields.ofPages.keys).containsExactly(0, 1)
        assertThat(reads).containsExactly(0, 1, 1).inOrder()
        // A page no longer kept is not read for a fill.
        fields.load(listOf(0)) { 1 }
        fields.reload(1, version = 3)
        assertThat(fields.ofPages.keys).containsExactly(0)
    }

    @Test
    fun eachFieldGetsTheKeyboardForWhatItHolds() {
        val text = widget(0)
        assertThat(keyboardOf(text).keyboardType).isEqualTo(KeyboardType.Text)
        assertThat(keyboardOf(text).autoCorrectEnabled).isTrue()
        assertThat(keyboardOf(text).imeAction).isEqualTo(ImeAction.Next)
        assertThat(keyboardOf(text.copy(format = TextFormat.Number)).keyboardType).isEqualTo(KeyboardType.Decimal)
        assertThat(keyboardOf(text.copy(format = TextFormat.Special)).keyboardType).isEqualTo(KeyboardType.Phone)
        // Dates and times are typed as their format says, letters and all.
        assertThat(keyboardOf(text.copy(format = TextFormat.Date)).keyboardType).isEqualTo(KeyboardType.Text)
        assertThat(keyboardOf(text.copy(format = TextFormat.Date)).autoCorrectEnabled).isFalse()
        val password = keyboardOf(text.copy(flags = FieldFlags(password = true)))
        assertThat(password.keyboardType).isEqualTo(KeyboardType.Password)
        assertThat(password.autoCorrectEnabled).isFalse()
        // Enter starts a new line in a field of several.
        assertThat(keyboardOf(text.copy(flags = FieldFlags(multiline = true))).imeAction).isEqualTo(ImeAction.Default)
    }

    private fun widget(page: Int) = FormWidget(WidgetId(page + 1), Rect(0f, 0f, 10f, 10f), FieldKind.Text, "field$page")
}
