// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.model.ChoiceOption
import org.junit.Test

/** Reading date patterns from field scripts, and where a list box's rows are (docs/adr/0051-choices-and-dates.md). */
class ChoicesAndDatesTest {
    @Test
    fun datePatternsAreReadFromEachWayScriptsCallTheDateFunctions() {
        assertThat(DatePatterns.of("""AFDate_FormatEx("dd/mm/yyyy");""")).isEqualTo("dd/mm/yyyy")
        assertThat(DatePatterns.of("AFDate_FormatEx('mmm d, yyyy')")).isEqualTo("mmm d, yyyy")
        assertThat(DatePatterns.of("AFDate_Format(2);")).isEqualTo("mm/dd/yy")
        assertThat(DatePatterns.of("AFDate_KeystrokeEx(\"yyyy-mm-dd\")")).isEqualTo("yyyy-mm-dd")
        assertThat(DatePatterns.of("AFDate_Keystroke(11)")).isEqualTo("mmmm d, yyyy")
        assertThat(DatePatterns.of("if (x) { AFDate_FormatEx( \"m/d/yy\" ); }")).isEqualTo("m/d/yy")
        assertThat(DatePatterns.of("""AFDate_FormatEx("dd\.mm\.yyyy")""")).isEqualTo("dd.mm.yyyy")
    }

    @Test
    fun scriptsWithoutAKnownDateCallHaveNoPattern() {
        assertThat(DatePatterns.of("AFNumber_Format(2, 0, 0, 0, \"\", true);")).isNull()
        assertThat(DatePatterns.of("AFDate_Format(99)")).isNull()
        assertThat(DatePatterns.of("AFDate_FormatEx(\"\")")).isNull()
        assertThat(DatePatterns.of("AFDate_FormatEx(pattern)")).isNull()
        assertThat(DatePatterns.of("MyAFDate_FormatEx(\"dd\")")).isNull()
        assertThat(DatePatterns.of("AFDate_FormatEx(\"${"d".repeat(101)}\")")).isNull()
    }

    @Test
    fun aComboBoxShowsTheTextOfItsChoiceOrWhatWasTyped() {
        val options = listOf(ChoiceOption("de", "Germany"), ChoiceOption("il", "Israel"))
        assertThat(ChoiceLooks.shownOf(options, "il")).isEqualTo("Israel")
        assertThat(ChoiceLooks.shownOf(options, "Portugal")).isEqualTo("Portugal")
    }

    @Test
    fun rowsAreWhereMuPdfWritesTheOptions() {
        // forms.pdf's toppings: 100 by 40 points, a border of 1, text as large as MuPDF makes it (12).
        val rows = ListRows(width = 100f, height = 40f, border = 1f, fontSize = 0f, topIndex = 0)
        assertThat(rows.shown).isEqualTo(2)
        // The first baseline is 1.116 sizes below the top inside the padding: 40 - 2 - 13.392.
        val first = checkNotNull(rows.areaOf(0))
        assertThat(first[0]).isEqualTo(1f)
        assertThat(first[2]).isEqualTo(99f)
        assertThat((first[1] + first[3]) / 2).isWithin(0.01f).of(40f - 2f - 13.392f + 3.6f)
        assertThat(first[3] - first[1]).isWithin(0.01f).of(13.392f)
        val second = checkNotNull(rows.areaOf(1))
        assertThat(first[1] - second[1]).isWithin(0.01f).of(13.392f)
        // Rows above the top one and below the box are not drawn.
        assertThat(ListRows(100f, 40f, 1f, 0f, topIndex = 2).areaOf(1)).isNull()
        assertThat(rows.areaOf(4)).isNull()
    }

    @Test
    fun aChoiceOutsideTheRowsShownScrollsTheListAsLittleAsFillsIt() {
        val rows = ListRows(width = 100f, height = 40f, border = 1f, fontSize = 0f, topIndex = 0)
        assertThat(rows.topShowing(1, options = 5)).isEqualTo(0)
        assertThat(rows.topShowing(2, options = 5)).isEqualTo(2)
        assertThat(rows.topShowing(4, options = 5)).isEqualTo(3)
        assertThat(rows.topShowing(-1, options = 5)).isEqualTo(0)
    }

    @Test
    fun chosenRowsAreMarkedInsideTheClipBeforeTheText() {
        val content = "/Tx BMC\nq\n1 1 98 38 re\nW\nn\nBT\n(Cheese) Tj\nET\nQ\nEMC\n".toByteArray()
        val rows = ListRows(100f, 40f, 1f, 0f, 0)
        val marked = String(ChoiceLooks.highlighted(content, rows, listOf(0)))
        assertThat(marked).startsWith("/Tx BMC\nq\n1 1 98 38 re\nW\nn\nq\n0.600006 0.756866 0.854904 rg\n1.000 ")
        assertThat(marked.indexOf(" re\nf\nQ\n")).isLessThan(marked.indexOf("BT"))
        // Nothing chosen, or no clip to draw inside, leaves the appearance as it is.
        assertThat(ChoiceLooks.highlighted(content, rows, emptyList())).isSameInstanceAs(content)
        val unclipped = "BT\n(Cheese) Tj\nET\n".toByteArray()
        assertThat(ChoiceLooks.highlighted(unclipped, rows, listOf(0))).isSameInstanceAs(unclipped)
    }
}
