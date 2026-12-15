// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import eu.gn33.papricot.core.ui.theme.PapricotTheme
import eu.gn33.papricot.feature.viewer.canvas.PageCaption
import eu.gn33.papricot.feature.viewer.canvas.PageCaptionText
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** What the top bars say where they have little room, as at a large font: the page in short, a hint on two lines. */
@RunWith(AndroidJUnit4::class)
class BarTitlesTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Before
    fun checkAccessibility() {
        composeRule.enableAccessibilityChecks()
    }

    private var width by mutableStateOf(WIDE)

    private fun show(content: @Composable () -> Unit) = composeRule.setContent {
        PapricotTheme { Box(Modifier.width(width)) { content() } }
    }

    @Test
    fun thePageIsSaidInShortWhereItDoesNotFitInFull() {
        show {
            PageCaptionText(CAPTION, MaterialTheme.typography.bodySmall, MaterialTheme.colorScheme.onSurfaceVariant)
        }
        composeRule.onNodeWithText(CAPTION.full).assertIsDisplayed()
        width = NARROWER
        composeRule.onNodeWithText(CAPTION.short).assertIsDisplayed()
        assertNone(CAPTION.full)
    }

    @Test
    fun aHintThatDoesNotFitItsLineTakesTheNamesLineToo() {
        show { AnnotateTitle(NAME, HINT, CAPTION) }
        composeRule.onNodeWithText(NAME).assertIsDisplayed()
        composeRule.onNodeWithText(HINT).assertIsDisplayed()
        assertNone(CAPTION.full)
        width = NARROW
        composeRule.onNodeWithText(HINT).assertIsDisplayed()
        assertNone(NAME)
    }

    private fun assertNone(text: String) {
        composeRule.onAllNodes(hasText(text)).assertCountEquals(0)
    }

    private companion object {
        val CAPTION = PageCaption("Page 1 of 1000", "1 / 1000")
        const val NAME = "Handbook.pdf"
        const val HINT = "Tap the last corner again to finish"
        val WIDE: Dp = 400.dp
        val NARROW: Dp = 100.dp

        /** Narrower than the full caption at the small body size, about 80 dp, and wider than the short one. */
        val NARROWER: Dp = 64.dp
    }
}
