// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** How [DialogButtons] places a dialog's buttons: in a row while they fit, else stacked with the main action on top. */
@RunWith(AndroidJUnit4::class)
class DialogButtonsTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Before
    fun checkAccessibility() {
        composeRule.enableAccessibilityChecks()
    }

    private fun show(width: Dp, direction: LayoutDirection) {
        composeRule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides direction) {
                Box(Modifier.width(width).testTag(AREA), contentAlignment = Alignment.TopEnd) {
                    DialogButtons {
                        PlainButton(onClick = {}, Modifier.testTag(CANCEL)) { Text("Cancel") }
                        FilledButton(onClick = {}, Modifier.testTag(MAIN)) { Text("Try again") }
                    }
                }
            }
        }
    }

    private fun bounds(tag: String): Rect = composeRule.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot

    @Test
    fun buttonsThatFitStandInARowWithTheMainActionAtTheEnd() {
        show(400.dp, LayoutDirection.Ltr)
        assertThat(bounds(MAIN).top).isEqualTo(bounds(CANCEL).top)
        assertThat(bounds(MAIN).left).isGreaterThan(bounds(CANCEL).right)
        assertThat(bounds(MAIN).right).isEqualTo(bounds(AREA).right)
    }

    @Test
    fun rightToLeftTheRowIsMirrored() {
        show(400.dp, LayoutDirection.Rtl)
        assertThat(bounds(MAIN).top).isEqualTo(bounds(CANCEL).top)
        assertThat(bounds(MAIN).right).isLessThan(bounds(CANCEL).left)
        assertThat(bounds(MAIN).left).isEqualTo(bounds(AREA).left)
    }

    @Test
    fun buttonsThatDoNotFitAreStackedAtTheEndWithTheMainActionOnTop() {
        show(150.dp, LayoutDirection.Ltr)
        assertThat(bounds(MAIN).bottom).isAtMost(bounds(CANCEL).top)
        assertThat(bounds(MAIN).right).isEqualTo(bounds(AREA).right)
        assertThat(bounds(CANCEL).right).isEqualTo(bounds(AREA).right)
    }

    @Test
    fun rightToLeftTheStackKeepsToTheEnd() {
        show(150.dp, LayoutDirection.Rtl)
        assertThat(bounds(MAIN).bottom).isAtMost(bounds(CANCEL).top)
        assertThat(bounds(MAIN).left).isEqualTo(bounds(AREA).left)
        assertThat(bounds(CANCEL).left).isEqualTo(bounds(AREA).left)
    }

    private companion object {
        const val AREA = "area"
        const val CANCEL = "cancel"
        const val MAIN = "main"
    }
}
