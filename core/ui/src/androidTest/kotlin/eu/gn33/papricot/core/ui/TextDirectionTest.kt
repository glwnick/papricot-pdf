// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.ui

import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.ui.theme.PapricotTheme
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Texts run the way their own words do, whichever way the screen is laid out, and start where the screen's lines do. */
@RunWith(AndroidJUnit4::class)
class TextDirectionTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Before
    fun checkAccessibility() {
        composeRule.enableAccessibilityChecks()
    }

    private fun layoutOf(direction: LayoutDirection, content: @Composable ((TextLayoutResult) -> Unit) -> Unit): TextLayoutResult {
        var layout: TextLayoutResult? = null
        composeRule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides direction) { PapricotTheme { content { layout = it } } }
        }
        composeRule.waitForIdle()
        return checkNotNull(layout)
    }

    private fun wide(text: String, direction: LayoutDirection) =
        layoutOf(direction) { onLayout -> Text(text, Modifier.width(300.dp), onTextLayout = onLayout) }

    @Test
    fun anEnglishSentenceEndsWithItsFullStopInARightToLeftScreen() {
        val layout = wide(ENGLISH, LayoutDirection.Rtl)
        assertThat(layout.getBoundingBox(ENGLISH.lastIndex).left).isGreaterThan(layout.getBoundingBox(ENGLISH.lastIndex - 1).left)
        // The screen's lines start at the right.
        assertThat(layout.getLineRight(0)).isWithin(1f).of(layout.size.width.toFloat())
    }

    @Test
    fun aHebrewSentenceEndsWithItsFullStopInALeftToRightScreen() {
        val layout = wide(HEBREW, LayoutDirection.Ltr)
        assertThat(layout.getBoundingBox(HEBREW.lastIndex).left).isLessThan(layout.getBoundingBox(HEBREW.lastIndex - 1).left)
        assertThat(layout.getLineLeft(0)).isWithin(1f).of(0f)
    }

    @Test
    fun aButtonThatHasRoomKeepsItsWordsOnOneLine() {
        val layout = layoutOf(LayoutDirection.Rtl) { onLayout ->
            PlainButton(onClick = {}) { Text("Save a copy…", onTextLayout = onLayout) }
        }
        assertThat(layout.lineCount).isEqualTo(1)
    }

    private companion object {
        const val ENGLISH = "This can be undone."
        const val HEBREW = "אפשר לבטל."
    }
}
