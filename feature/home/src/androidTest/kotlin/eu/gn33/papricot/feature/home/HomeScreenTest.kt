// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.home

import android.view.KeyEvent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.storage.RecentDocument
import eu.gn33.papricot.core.ui.Incognito
import eu.gn33.papricot.core.ui.LocalIncognito
import eu.gn33.papricot.core.ui.theme.PapricotTheme
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs
import kotlin.math.roundToInt
import eu.gn33.papricot.core.ui.R as UiR

/** Home with and without recent documents: what it shows, and what each control asks for. */
@RunWith(AndroidJUnit4::class)
class HomeScreenTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Before
    fun checkAccessibility() {
        composeRule.enableAccessibilityChecks()
    }

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val calls = mutableListOf<String>()
    private var state: HomeUiState by mutableStateOf(HomeUiState.Loading)

    private val actions = HomeActions(
        openPicker = { calls += "picker" },
        merge = { onlyPictures -> calls += if (onlyPictures) "pictures" else "merge" },
        search = { calls += "search $it" },
        history = HistoryActions(
            clear = { calls += "clear" },
            setHistoryOff = { calls += "history off $it" },
            setIncognito = { calls += "incognito $it" },
        ),
        recents = RecentActions(
            open = { calls += "open ${it.displayName}" },
            setFavorite = { document, favorite -> calls += "favorite ${document.displayName} $favorite" },
            remove = { calls += "remove ${it.displayName}" },
        ),
    )

    private fun show(shown: HomeUiState) {
        state = shown
        composeRule.setContent { PapricotTheme { HomeScreen(state, actions) } }
    }

    private fun text(id: Int, vararg values: Any) = context.getString(id, *values)

    private fun ready(favorites: List<RecentDocument> = emptyList(), others: List<RecentDocument> = emptyList(), query: String = "") =
        HomeUiState.Ready(
            favorites,
            others,
            query,
            hasRecents = favorites.isNotEmpty() || others.isNotEmpty() || query.isNotEmpty(),
            historyOff = false
        )

    private fun openMenu() = composeRule.onNodeWithContentDescription(text(R.string.home_more_options)).performClick()

    @Test
    fun withoutRecentsHomeShowsWhatTheAppIsAndOpensThePicker() {
        show(ready())

        composeRule.onNodeWithText(text(R.string.home_tagline)).assertIsDisplayed()
        composeRule.onNodeWithText(text(R.string.home_open_pdf)).performClick()
        assertThat(calls).containsExactly("picker")
        openMenu()
        composeRule.onNodeWithText(text(R.string.home_clear_recents)).assertIsNotEnabled()
        // Merging needs no recent documents.
        composeRule.onNodeWithText(text(R.string.home_merge)).performClick()
        assertThat(calls).containsExactly("picker", "merge").inOrder()
        composeRule.onNodeWithText(text(R.string.home_merge)).assertDoesNotExist()
        openMenu()
        composeRule.onNodeWithText(text(R.string.home_pictures)).performClick()
        assertThat(calls.last()).isEqualTo("pictures")
    }

    /** The keyboard's focus is marked with a ring just outside the button (ADR 0024), in the theme's primary color. */
    @Test
    fun theButtonWithTheKeyboardsFocusHasARing() {
        state = ready()
        var primary = Color.Unspecified
        composeRule.setContent {
            PapricotTheme {
                primary = MaterialTheme.colorScheme.primary
                HomeScreen(state, actions)
            }
        }
        val button = composeRule.onNodeWithText(text(R.string.home_open_pdf))
        assertThat(isRingColor(besideTheLeftEdgeOf(button), primary)).isFalse()

        // Android leaves touch mode only for real key events, which Compose's test input does not send.
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        repeat(TABS_TO_THE_BUTTON) {
            instrumentation.sendKeySync(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_TAB))
            instrumentation.sendKeySync(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_TAB))
        }
        composeRule.waitForIdle()
        button.assertIsFocused()
        assertThat(isRingColor(besideTheLeftEdgeOf(button), primary)).isTrue()
    }

    /** The color of the screen in the middle of where the ring is drawn: 3 dp left of [node], halfway down. */
    private fun besideTheLeftEdgeOf(node: SemanticsNodeInteraction): Color {
        val bounds = node.fetchSemanticsNode().boundsInRoot
        val x = bounds.left - with(composeRule.density) { RING_MIDDLE.toPx() }
        return composeRule.onRoot().captureToImage().toPixelMap()[x.roundToInt(), bounds.center.y.roundToInt()]
    }

    private fun isRingColor(color: Color, primary: Color) = listOf(
        color.red - primary.red,
        color.green - primary.green,
        color.blue - primary.blue,
    ).all { abs(it) < TOLERANCE }

    @Test
    fun recentsShowFavoritesFirstUnderTheirHeadings() {
        show(ready(favorites = listOf(CONTRACT), others = listOf(ATLAS, BUDGET)))

        composeRule.onNode(isHeading() and hasText(text(R.string.home_favorites))).assertIsDisplayed()
        composeRule.onNode(isHeading() and hasText(text(R.string.home_recent))).assertIsDisplayed()
        val tops = listOf(CONTRACT, ATLAS, BUDGET).map { composeRule.onNodeWithText(it.displayName).fetchSemanticsNode().boundsInRoot.top }
        assertThat(tops).isInStrictOrder()
        composeRule.onNodeWithText(ATLAS.displayName).performClick()
        assertThat(calls).containsExactly("open Atlas.pdf")
    }

    @Test
    fun withoutFavoritesThereAreNoHeadings() {
        show(ready(others = listOf(ATLAS)))

        composeRule.onNodeWithText(text(R.string.home_recent)).assertDoesNotExist()
        composeRule.onNodeWithText(text(R.string.home_favorites)).assertDoesNotExist()
    }

    @Test
    fun theSearchFieldSearchesAndSaysWhenNothingMatches() {
        show(ready(others = listOf(ATLAS)))
        composeRule.onNodeWithText(text(R.string.home_search)).performTextInput("zebra")
        composeRule.waitForIdle()
        assertThat(calls).containsExactly("search zebra")

        state = ready(query = "zebra")
        composeRule.onNodeWithText(text(R.string.home_no_match, "zebra")).assertIsDisplayed()
    }

    /** The list is filtered in the background, so its state comes back after the next letters were typed. */
    @Test
    fun typingFasterThanTheSearchLosesNoLetters() {
        val asked = mutableListOf<String>()
        state = ready(others = listOf(ATLAS))
        composeRule.setContent { PapricotTheme { HomeScreen(state, HomeActions(openPicker = {}, search = { asked += it })) } }
        val field = composeRule.onNode(hasSetTextAction())
        "invoice".forEach { letter ->
            field.performTextInput(letter.toString())
            // What the search found two letters ago arrives now.
            state = ready(others = listOf(ATLAS), query = asked.dropLast(2).lastOrNull().orEmpty())
            composeRule.waitForIdle()
        }
        assertThat(asked.last()).isEqualTo("invoice")
        field.assert(hasText("invoice"))
    }

    @Test
    fun theWelcomeScrollsWhereItDoesNotFit() {
        composeRule.setContent {
            PapricotTheme {
                val density = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
                    Box(Modifier.size(320.dp, 260.dp)) { HomeScreen(ready(), actions) }
                }
            }
        }
        composeRule.onNodeWithText(text(R.string.home_open_pdf)).performScrollTo().assertIsDisplayed().performClick()
        assertThat(calls).containsExactly("picker")
    }

    @Test
    fun aRowMenuTogglesTheFavoriteAndRemoves() {
        show(ready(favorites = listOf(CONTRACT), others = listOf(ATLAS)))

        composeRule.onNodeWithContentDescription(text(R.string.home_document_options, ATLAS.displayName)).performClick()
        composeRule.onNodeWithText(text(R.string.home_add_favorite)).performClick()
        composeRule.onNodeWithContentDescription(text(R.string.home_document_options, CONTRACT.displayName)).performClick()
        composeRule.onNodeWithText(text(R.string.home_remove_favorite)).performClick()
        composeRule.onNodeWithContentDescription(text(R.string.home_document_options, ATLAS.displayName)).performClick()
        composeRule.onNodeWithText(text(R.string.home_remove_recent)).performClick()

        assertThat(calls).containsExactly("favorite Atlas.pdf true", "favorite Contract.pdf false", "remove Atlas.pdf").inOrder()
    }

    @Test
    fun clearingAsksFirstAndCancelKeepsTheList() {
        show(ready(others = listOf(ATLAS)))

        openMenu()
        composeRule.onNodeWithText(text(R.string.home_clear_recents)).performClick()
        composeRule.onNodeWithText(text(R.string.home_clear_message)).assertIsDisplayed()
        composeRule.onNodeWithText(text(R.string.home_cancel)).performClick()
        assertThat(calls).isEmpty()

        openMenu()
        composeRule.onNodeWithText(text(R.string.home_clear_recents)).performClick()
        composeRule.onNodeWithText(text(R.string.home_clear)).performClick()
        assertThat(calls).containsExactly("clear")
        composeRule.onNodeWithText(text(R.string.home_clear_message)).assertDoesNotExist()
    }

    @Test
    fun turningHistoryOffAsksFirstWhenThereIsAListToLose() {
        show(ready(others = listOf(ATLAS)))

        openMenu()
        composeRule.onNodeWithText(text(R.string.home_keep_recents))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.On))
            .performClick()
        composeRule.onNodeWithText(text(R.string.home_history_off_message)).assertIsDisplayed()
        composeRule.onNodeWithText(text(R.string.home_history_off)).performClick()

        assertThat(calls).containsExactly("history off true")
    }

    @Test
    fun withHistoryOffHomeShowsTheWelcomeAndTheSwitchTurnsItBackOn() {
        show(HomeUiState.Ready(emptyList(), emptyList(), "", hasRecents = false, historyOff = true))

        composeRule.onNodeWithText(text(R.string.home_tagline)).assertIsDisplayed()
        openMenu()
        composeRule.onNodeWithText(text(R.string.home_keep_recents))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.Off))
            .performClick()

        // Turning history on loses nothing, so it needs no confirmation.
        assertThat(calls).containsExactly("history off false")
    }

    @Test
    fun theMenuTurnsIncognitoOnAndTheBarShowsItWhileOn() {
        show(ready(others = listOf(ATLAS)))
        composeRule.onNodeWithContentDescription(text(UiR.string.ui_incognito_on)).assertDoesNotExist()

        openMenu()
        composeRule.onNodeWithText(text(R.string.home_incognito))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.Off))
            .performClick()

        // Nothing is deleted, so it needs no confirmation.
        assertThat(calls).containsExactly("incognito true")
    }

    @Test
    fun theIncognitoSignSaysWhatItDoesAndTurnsItOff() {
        state = ready(others = listOf(ATLAS)).copy(incognito = true)
        val incognito = Incognito(on = true, turnOff = { calls += "incognito off" })
        composeRule.setContent {
            PapricotTheme { CompositionLocalProvider(LocalIncognito provides incognito) { HomeScreen(state, actions) } }
        }

        composeRule.onNodeWithContentDescription(text(UiR.string.ui_incognito_on)).assertIsDisplayed().performClick()
        composeRule.onNodeWithText(text(UiR.string.ui_incognito_explained)).assertIsDisplayed()
        composeRule.onNodeWithText(text(UiR.string.ui_incognito_turn_off)).performClick()

        assertThat(calls).containsExactly("incognito off")
        openMenu()
        composeRule.onNodeWithText(text(R.string.home_incognito))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.On))
    }

    private companion object {
        /** "More options", then "Open PDF". */
        const val TABS_TO_THE_BUTTON = 2
        const val TOLERANCE = 0.02f
        val RING_MIDDLE = 3.dp
        val ATLAS = RecentDocument("content://a", "Atlas.pdf", lastOpenedAt = 3, favorite = false)
        val BUDGET = RecentDocument("content://b", "Budget.pdf", lastOpenedAt = 2, favorite = false)
        val CONTRACT = RecentDocument("content://c", "Contract.pdf", lastOpenedAt = 1, favorite = true)
    }
}
