// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.engine.api.ByteArraySource
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.testing.engine.openOrFail
import eu.gn33.papricot.core.testing.engine.pdfOf
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The order of a page's fields for each value of its `/Tabs` (docs/adr/0052-field-navigation.md): four fields in two rows,
 * listed "d", "a", "c", "b", and in the structure of a tagged page "c", "b", "d", with "a" outside of it.
 *
 * ```
 * a b
 * c d
 * ```
 */
@RunWith(AndroidJUnit4::class)
class TabOrderTest {
    @Test
    fun withoutAnOrderOfItsOwnAPageGoesByRows() = assertOrder("", "a b c d")

    @Test
    fun rows() = assertOrder("/Tabs /R", "a b c d")

    @Test
    fun columns() = assertOrder("/Tabs /C", "a c b d")

    @Test
    fun rowsAndColumnsStartFromTheRightInARightToLeftDocument() {
        assertOrder("/Tabs /R", "b a d c", direction = "/R2L")
        assertOrder("/Tabs /C", "b d a c", direction = "/R2L")
    }

    @Test
    fun theOrderOfTheAnnotationsAndOfTheWidgetsIsTheirOwn() {
        assertOrder("/Tabs /A", "d a c b")
        assertOrder("/Tabs /W", "d a c b")
    }

    @Test
    fun structureGoesAsTheStructureTreeDoesThenByRows() = assertOrder("/Tabs /S", "c b d a")

    @Test
    fun structureWithoutATreeGoesByRows() = assertOrder("/Tabs /S", "a b c d", structure = "")

    @Test
    fun aStructureThatComesBackToItselfGoesByRowsAndEnds() {
        // Every element's parent is itself.
        assertOrder("/Tabs /S", "a b c d", structure = TREE, parents = listOf(ELEMENT_B, ELEMENT_C, ELEMENT_D))
    }

    @Test
    fun anUnknownOrderGoesByRows() = assertOrder("/Tabs /X", "a b c d")

    private fun assertOrder(
        tabs: String,
        expected: String,
        direction: String = "/L2R",
        structure: String = TREE,
        parents: List<Int> = listOf(SECTION_TWO, SECTION_ONE, SECTION_TWO),
    ) = runTest {
        val file = ByteArraySource("tabs.pdf", form(tabs, direction, structure, parents))
        MuPdfDocumentEngine().openOrFail(file).use { session ->
            assertThat(session.formWidgets(PageIndex(0)).joinToString(" ") { it.name }).isEqualTo(expected)
        }
    }

    private companion object {
        const val TREE = "/StructTreeRoot 9 0 R"

        // The numbers of the structure's elements: two sections, "c" in the first, and "b" and "d" in the second.
        const val SECTION_ONE = 10
        const val SECTION_TWO = 11
        const val ELEMENT_B = 12
        const val ELEMENT_C = 13
        const val ELEMENT_D = 14

        fun form(tabs: String, direction: String, structure: String, parents: List<Int>): ByteArray {
            fun widget(name: String, x: Int, y: Int, structParent: String = "") =
                "<< /Type /Annot /Subtype /Widget /FT /Tx /T ($name) /F 4 /P 3 0 R /Rect [$x $y ${x + 80} ${y + 20}] $structParent >>"

            fun element(parent: Int, widget: Int) =
                "<< /Type /StructElem /S /Form /P $parent 0 R /K << /Type /OBJR /Obj $widget 0 R >> >>"
            val (parentOfB, parentOfC, parentOfD) = parents
            return pdfOf(
                listOf(
                    "<< /Type /Catalog /Pages 2 0 R /AcroForm 4 0 R /ViewerPreferences << /Direction $direction >> $structure >>",
                    "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
                    "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 300 200] /Annots [8 0 R 5 0 R 7 0 R 6 0 R] $tabs >>",
                    "<< /Fields [5 0 R 6 0 R 7 0 R 8 0 R] /DA (/Helv 0 Tf 0 g) >>",
                    widget("a", 20, 150),
                    widget("b", 160, 150, "/StructParent 0"),
                    widget("c", 20, 100, "/StructParent 1"),
                    widget("d", 160, 100, "/StructParent 2"),
                    "<< /Type /StructTreeRoot /K [10 0 R 11 0 R] " +
                        "/ParentTree << /Nums [0 $ELEMENT_B 0 R 1 $ELEMENT_C 0 R 2 $ELEMENT_D 0 R] >> >>",
                    "<< /Type /StructElem /S /Sect /P 9 0 R /K $ELEMENT_C 0 R >>",
                    "<< /Type /StructElem /S /Sect /P 9 0 R /K [$ELEMENT_B 0 R $ELEMENT_D 0 R] >>",
                    element(parentOfB, widget = 6),
                    element(parentOfC, widget = 7),
                    element(parentOfD, widget = 8),
                ),
            )
        }
    }
}
