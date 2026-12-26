// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.model.AnnotationId
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.PageOrder
import eu.gn33.papricot.core.model.WidgetId
import eu.gn33.papricot.feature.viewer.canvas.PageIds
import org.junit.Test

/** Edits that waited while pages moved (docs/adr/0065-following-pages.md). */
class QueuedEditsTest {
    private val then = PageIds.opened(4)

    /** The last page comes first and the second is gone. */
    private val now = then.moved(PageOrder.of(intArrayOf(3, 0, 2), 4))

    private fun delete(page: Int) = DocumentEdit.DeleteAnnotations(PageIndex(page), listOf(AnnotationId(7)))

    @Test
    fun anEditGoesToThePageItWasMeantFor() {
        assertThat(delete(3).following(then, now)).isEqualTo(delete(0))
        val toggle = DocumentEdit.ToggleField(PageIndex(0), WidgetId(5))
        assertThat(toggle.following(then, now)).isEqualTo(toggle.copy(page = PageIndex(1)))
    }

    @Test
    fun anEditOfAPageThatIsGoneIsNotMade() {
        assertThat(delete(1).following(then, now)).isNull()
    }

    @Test
    fun aChangeOfThePagesIsMadeOnlyToThoseItWasChosenAmong() {
        val move = DocumentEdit.MovePages(listOf(PageIndex(0)), before = 2)
        assertThat(move.following(then, now)).isNull()
        val back = now.moved(PageOrder.of(intArrayOf(1, 0, 2), 3)).moved(PageOrder.of(intArrayOf(1, 0, 2), 3))
        assertThat(move.following(now, back)).isEqualTo(move)
    }

    @Test
    fun outlineEntriesKeepThePagesThatAreThere() {
        val entries = DocumentEdit.AddOutlineEntries(
            "Bookmarks",
            listOf(DocumentEdit.OutlineEntry("Gone", PageIndex(1)), DocumentEdit.OutlineEntry("Last", PageIndex(3))),
        )
        val following = entries.following(then, now) as DocumentEdit.AddOutlineEntries
        assertThat(following.entries).containsExactly(DocumentEdit.OutlineEntry("Last", PageIndex(0)))
    }
}
