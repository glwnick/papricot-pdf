// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.settings

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.engine.api.ByteArraySource
import eu.gn33.papricot.core.engine.api.FontReading
import eu.gn33.papricot.core.model.FontDetails
import eu.gn33.papricot.core.storage.FontAdded
import eu.gn33.papricot.core.storage.ImportedFont
import eu.gn33.papricot.core.storage.ImportedFonts
import eu.gn33.papricot.core.testing.engine.FakeFontReader
import eu.gn33.papricot.core.ui.theme.PapricotTheme
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import eu.gn33.papricot.core.ui.R as UiR

/** The fonts for added text: what the list shows, removing one with undo, and what is said of picked files. */
@RunWith(AndroidJUnit4::class)
class FontsScreenTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Before
    fun checkAccessibility() {
        composeRule.enableAccessibilityChecks()
    }

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val folder = File(context.cacheDir, "fonts-test")

    @After
    fun deleteFonts() {
        folder.deleteRecursively()
    }

    private fun text(id: Int, vararg words: Any) = context.getString(id, *words)

    @Test
    fun theAppsFontsAndTheUsersAreListed() {
        val fonts = listOf(ImportedFont("1", FontDetails("Garamond", "Italic", italic = true)), ImportedFont("2", FontDetails("", "")))
        composeRule.setContent { PapricotTheme { FontsScreen(fonts, busy = false, FontsActions(), {}) } }
        for (name in listOf("Noto Sans", "Noto Serif", "Noto Sans Mono", "Garamond", text(R.string.fonts_unnamed))) {
            composeRule.onNodeWithText(name).assertIsDisplayed()
        }
        composeRule.onNodeWithContentDescription(text(R.string.fonts_remove, "Garamond Italic")).assertIsDisplayed()
    }

    @Test
    fun aRemovedFontComesBackWithUndo() {
        val viewModel = FontsViewModel(ImportedFonts(folder, FakeFontReader())) { error("Not asked") }
        composeRule.setContent { PapricotTheme { FontsRoute(viewModel, {}) } }
        val file = FakeFontReader.fileOf(FontDetails("Garamond", "Regular"))
        viewModel.addFrom(listOf(suspend { ByteArraySource("a.ttf", file) }))
        composeRule.waitUntil { viewModel.fonts.value?.size == 1 }
        composeRule.onNodeWithText(context.resources.getQuantityString(R.plurals.fonts_added, 1, 1)).assertIsDisplayed()

        composeRule.onNodeWithContentDescription(text(R.string.fonts_remove, "Garamond Regular")).performClick()
        composeRule.waitUntil { viewModel.fonts.value?.isEmpty() == true }
        composeRule.onNodeWithText(text(R.string.fonts_removed)).assertIsDisplayed()
        composeRule.onNodeWithText(text(UiR.string.ui_undo)).performClick()
        composeRule.waitUntil { viewModel.fonts.value?.size == 1 }
        composeRule.onNodeWithText("Garamond").assertIsDisplayed()
    }

    @Test
    fun whatIsSaidFollowsWhatBecameOfTheFiles() {
        val kept = FontAdded.Kept(ImportedFont("1", FontDetails("A", "")), isNew = true)
        val none = FontAdded.Refused(FontReading.NoFont)
        val resources = context.resources
        val words = mapOf(
            listOf(kept) to resources.getQuantityString(R.plurals.fonts_added, 1, 1),
            listOf(kept, kept.copy(isNew = false), kept) to resources.getQuantityString(R.plurals.fonts_added, 2, 2),
            listOf(kept.copy(isNew = false)) to resources.getQuantityString(R.plurals.fonts_known, 1),
            listOf(none) to text(R.string.fonts_not_one),
            listOf(FontAdded.Refused(FontReading.NotAllowed)) to text(R.string.fonts_not_allowed),
            listOf(FontAdded.Refused(FontReading.ReadError)) to text(R.string.fonts_unreadable),
            listOf(kept, none) to resources.getQuantityString(R.plurals.fonts_refused, 1, 1),
        )
        for ((fonts, expected) in words) assertThat(wordsFor(fonts, resources)).isEqualTo(expected)
    }
}
