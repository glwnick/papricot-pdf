// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.settings

import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.settings.Annotating
import eu.gn33.papricot.core.settings.Appearance
import eu.gn33.papricot.core.settings.Privacy
import eu.gn33.papricot.core.settings.ReadingOptions
import eu.gn33.papricot.core.settings.Theme
import eu.gn33.papricot.core.ui.theme.PapricotTheme
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import eu.gn33.papricot.core.ui.R as UiR

/** The settings screen: what it shows, what each row asks for, and the confirmations before deleting. */
@RunWith(AndroidJUnit4::class)
class SettingsScreenTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Before
    fun checkAccessibility() {
        composeRule.enableAccessibilityChecks()
    }

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val calls = mutableListOf<String>()
    private var state: SettingsUiState? by mutableStateOf(STATE)

    private val actions = SettingsActions(
        setTheme = {
            calls += "theme $it"
            state = state?.copy(appearance = state!!.appearance.copy(theme = it))
        },
        setWallpaperColors = { calls += "wallpaper $it" },
        reading = ReadingActions(setVolumeKeys = { calls += "volume $it" }, setKeepScreenOn = { calls += "screen $it" }),
        setFormScripts = { calls += "scripts $it" },
        annotating = AnnotatingActions(
            setStylusOnly = { calls += "stylus $it" },
            setAuthor = {
                calls += "author $it"
                state = state?.copy(annotating = state!!.annotating.copy(author = it))
            },
        ),
        privacy = PrivacyActions(
            setHistoryOff = { calls += "history off $it" },
            clearRecents = { calls += "clear" },
            setIncognito = { calls += "incognito $it" },
            setHideFromScreenshots = { calls += "hide $it" },
            deleteAllData = { calls += "delete all" },
        ),
    )
    private val navigation =
        SettingsNavigation(
            back = { calls += "back" },
            fonts = { calls += "fonts" },
            signatures = { calls += "signatures" },
            certificates = { calls += "certificates" },
            crashReports = { calls += "crash reports" },
            about = { calls += "about" },
        )

    private fun show(shown: SettingsUiState?) {
        state = shown
        composeRule.setContent { PapricotTheme { SettingsScreen(state, actions, navigation) } }
    }

    private fun text(id: Int) = context.getString(id)

    /** The row with [id]'s text, scrolled to. */
    private fun row(id: Int): SemanticsNodeInteraction = scrolledTo(hasText(text(id)))

    /** The node [matcher] finds, scrolled to, clear of the top bar the list goes under: it composes only the rows in view. */
    private fun scrolledTo(matcher: SemanticsMatcher): SemanticsNodeInteraction {
        val list = composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(matcher)
        val found = composeRule.onNode(matcher)
        val bar = with(composeRule.density) { TOP_BAR.toPx() }
        val hidden = bar - found.fetchSemanticsNode().positionInRoot.y
        if (hidden > 0) list.performSemanticsAction(SemanticsActions.ScrollBy) { val _ = it(0f, -hidden) }
        return found
    }

    @Test
    fun showsEachSectionWithTheCurrentSettings() {
        show(STATE.copy(reading = ReadingOptions(volumeKeysTurnPages = true), crashReports = 2))

        val headings =
            listOf(
                R.string.settings_appearance,
                R.string.settings_reading,
                R.string.settings_forms,
                R.string.settings_annotating,
                R.string.settings_signing,
                R.string.settings_privacy,
            )
        for (heading in headings) {
            scrolledTo(hasText(text(heading)) and isHeading()).assertIsDisplayed()
        }
        scrolledTo(hasText(text(R.string.settings_theme_system))).assertIsDisplayed()
        row(R.string.settings_volume_keys).assertIsOn()
        row(R.string.settings_screen_on).assertIsOff()
        row(R.string.settings_form_scripts).assertIsOn()
        row(R.string.settings_stylus_only).assertIsOff()
        scrolledTo(hasText(text(R.string.settings_author_none))).assertIsDisplayed()
        row(R.string.settings_keep_recents).assertIsOn()
        scrolledTo(hasText(context.resources.getQuantityString(R.plurals.settings_crash_reports_count, 2, 2)))
        row(R.string.settings_about).assertIsDisplayed()
    }

    @Test
    fun whatIsSavedToSignWithIsCountedAndLeadsToItsScreen() {
        show(STATE.copy(signing = SigningCounts(signatures = 2, certificates = 1)))

        scrolledTo(hasText(context.resources.getQuantityString(R.plurals.settings_signatures_count, 2, 2))).performClick()

        scrolledTo(hasText(context.resources.getQuantityString(R.plurals.settings_certificates_count, 1, 1))).performClick()

        assertThat(calls).containsExactly("signatures", "certificates").inOrder()
    }

    @Test
    fun theFontsAreASettingOfTheirOwn() {
        show(STATE)
        scrolledTo(hasText(text(R.string.settings_fonts))).performClick()
        assertThat(calls).containsExactly("fonts")
    }

    @Test
    fun nothingShowsUntilTheSettingsAreRead() {
        show(null)
        composeRule.onNodeWithText(text(R.string.settings_title)).assertIsDisplayed()
        composeRule.onNodeWithText(text(R.string.settings_theme)).assertDoesNotExist()
    }

    @Test
    fun eachSwitchAsksForItsChange() {
        show(STATE)

        row(R.string.settings_volume_keys).performClick()
        row(R.string.settings_screen_on).performClick()
        row(R.string.settings_form_scripts).performClick()
        row(R.string.settings_stylus_only).performClick()
        val expected = mutableListOf("volume true", "screen true", "scripts false", "stylus true")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            row(R.string.settings_wallpaper_colors).assertIsOn().performClick()
            expected.add(0, "wallpaper false")
        } else {
            // Android 11 and older have no wallpaper colors to use.
            composeRule.onNodeWithText(text(R.string.settings_wallpaper_colors)).assertDoesNotExist()
        }

        assertThat(calls).containsExactlyElementsIn(expected)
    }

    @Test
    fun theAuthorNameIsTypedInADialogAndShownInItsRow() {
        show(STATE)

        row(R.string.settings_author).performClick()
        val field = composeRule.onNodeWithTag(AUTHOR_FIELD_TAG)
        field.assertIsFocused().performTextInput("Alex")
        composeRule.onNodeWithText(text(R.string.settings_author_save)).performClick()
        composeRule.onNode(isDialog()).assertDoesNotExist()
        assertThat(calls).containsExactly("author Alex")
        scrolledTo(hasText("Alex")).assertIsDisplayed()

        // The dialog starts with the name, all of it chosen, and cancelling keeps it.
        row(R.string.settings_author).performClick()
        field.assertTextContains("Alex").performTextInput("Sam")
        composeRule.onNodeWithText(text(R.string.settings_cancel)).performClick()
        composeRule.onNode(isDialog()).assertDoesNotExist()
        assertThat(calls).containsExactly("author Alex")
    }

    @Test
    fun anAuthorNameStopsAtItsLongest() {
        show(STATE)

        row(R.string.settings_author).performClick()
        composeRule.onNodeWithTag(AUTHOR_FIELD_TAG).performTextInput("y".repeat(Annotating.MAX_AUTHOR + 5))
        composeRule.onNodeWithText(text(R.string.settings_author_save)).performClick()
        assertThat(calls).containsExactly("author ${"y".repeat(Annotating.MAX_AUTHOR)}")
    }

    @Test
    fun aThemeChosenInTheSheetAppliesAtOnceAndTheSheetStays() {
        show(STATE)

        row(R.string.settings_theme).performClick()
        composeRule.onNodeWithText(text(R.string.settings_theme_pages)).assertIsDisplayed()
        choice(Theme.System).assertIsSelected()
        choice(Theme.Dark).performClick()
        composeRule.waitForIdle()

        assertThat(calls).containsExactly("theme Dark")
        composeRule.onNodeWithText(text(R.string.settings_theme_pages)).assertIsDisplayed()
        choice(Theme.Dark).assertIsSelected()
        choice(Theme.System).assertIsNotSelected()
    }

    @Test
    fun turningHistoryOffWithRecentFilesAsksFirst() {
        show(STATE)

        row(R.string.settings_keep_recents).performClick()
        composeRule.onNode(isDialog()).assertIsDisplayed()
        composeRule.onNodeWithText(text(R.string.settings_cancel)).performClick()
        composeRule.onNode(isDialog()).assertDoesNotExist()
        assertThat(calls).isEmpty()

        row(R.string.settings_keep_recents).performClick()
        composeRule.onNodeWithText(text(R.string.settings_history_off_title)).assertIsDisplayed()
        composeRule.onNodeWithText(text(R.string.settings_history_off)).performClick()

        assertThat(calls).containsExactly("history off true")
    }

    @Test
    fun withNoRecentFilesHistoryTurnsOffAndOnWithoutAsking() {
        show(STATE.copy(hasRecents = false))
        composeRule.onNodeWithText(text(R.string.settings_clear_recents)).assertDoesNotExist()

        row(R.string.settings_keep_recents).performClick()
        state = state!!.copy(historyOff = true)
        composeRule.onNodeWithText(text(R.string.settings_keep_recents_off)).assertIsDisplayed()
        row(R.string.settings_keep_recents).assertIsOff().performClick()

        composeRule.onNode(isDialog()).assertDoesNotExist()
        assertThat(calls).containsExactly("history off true", "history off false").inOrder()
    }

    @Test
    fun clearingTheRecentFilesAsksFirst() {
        show(STATE)

        row(R.string.settings_clear_recents).performClick()
        composeRule.onNodeWithText(text(R.string.settings_clear_title)).assertIsDisplayed()
        composeRule.onNodeWithText(text(R.string.settings_clear)).performClick()

        assertThat(calls).containsExactly("clear")
    }

    @Test
    fun thePrivacySwitchesShowAndAskForTheirChange() {
        show(STATE.copy(privacy = Privacy(incognito = true)))

        row(R.string.settings_incognito).assertIsOn().performClick()
        row(R.string.settings_hide_screenshots).assertIsOff().performClick()

        composeRule.onNode(isDialog()).assertDoesNotExist()
        assertThat(calls).containsExactly("incognito false", "hide true").inOrder()
    }

    @Test
    fun deletingAllDataAsksFirst() {
        show(STATE)

        row(R.string.settings_delete_all_data).performClick()
        composeRule.onNodeWithText(text(R.string.settings_delete_all_message)).assertIsDisplayed()
        composeRule.onNodeWithText(text(R.string.settings_cancel)).performClick()
        composeRule.onNode(isDialog()).assertDoesNotExist()
        assertThat(calls).isEmpty()

        row(R.string.settings_delete_all_data).performClick()
        composeRule.onNodeWithText(text(R.string.settings_delete_all)).performClick()

        assertThat(calls).containsExactly("delete all")
    }

    @Test
    fun crashReportsAboutAndBackLeadOn() {
        show(STATE)

        scrolledTo(hasText(text(R.string.settings_crash_reports_none))).assertIsDisplayed()
        row(R.string.settings_crash_reports).performClick()
        row(R.string.settings_about).performClick()
        composeRule.onNodeWithContentDescription(text(UiR.string.ui_back)).performClick()

        assertThat(calls).containsExactly("crash reports", "about", "back").inOrder()
    }

    /** A theme's radio row in the sheet; the settings row behind it may show the same name. */
    private fun choice(theme: Theme) = composeRule.onNode(hasText(text(theme.label)) and isSelectable())

    private companion object {
        /** The top bar and the status bar over it, at most. */
        val TOP_BAR = 112.dp

        val STATE =
            SettingsUiState(Appearance(Theme.System), ReadingOptions(), historyOff = false, Privacy(), hasRecents = true, crashReports = 0)
    }
}
