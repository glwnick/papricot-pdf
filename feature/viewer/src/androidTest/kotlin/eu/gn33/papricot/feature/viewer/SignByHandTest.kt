// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.engine.api.DocumentEngine
import eu.gn33.papricot.core.engine.api.DocumentPassword
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.DocumentSource
import eu.gn33.papricot.core.engine.api.OpenResult
import eu.gn33.papricot.core.model.Annotation
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.settings.Annotating
import eu.gn33.papricot.core.storage.DocumentHistory
import eu.gn33.papricot.core.storage.DocumentSources
import eu.gn33.papricot.core.storage.SignatureKind
import eu.gn33.papricot.core.storage.StampPicture
import eu.gn33.papricot.core.testing.engine.FakeDocumentEngine
import eu.gn33.papricot.core.testing.engine.FormsDocument
import eu.gn33.papricot.core.testing.engine.TestPictures
import eu.gn33.papricot.core.ui.theme.PapricotTheme
import eu.gn33.papricot.feature.viewer.canvas.DOCUMENT_CANVAS_TAG
import eu.gn33.papricot.feature.viewer.canvas.formFieldTag
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs
import eu.gn33.papricot.core.model.Rect as PageRect

/** Signing by hand in Fill & Sign mode (docs/adr/0058-placing-signatures.md): placing, moving, resizing and flattening. */
@RunWith(AndroidJUnit4::class)
class SignByHandTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Before
    fun checkAccessibility() {
        composeRule.enableAccessibilityChecks()
    }

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val fake = FakeDocumentEngine()
    private val sessions = mutableListOf<DocumentSession>()
    private val engine = object : DocumentEngine by fake {
        override suspend fun open(source: DocumentSource, password: DocumentPassword?) =
            fake.open(source, password).also { if (it is OpenResult.Opened) sessions += it.session }
    }
    private lateinit var viewModel: ViewerViewModel
    private var annotating by mutableStateOf(Annotating())
    private val hands = Hands(composeRule)

    /** What the app is asked to choose a signature with; null while it is not. */
    private var choice: SignatureChoice? by mutableStateOf(null)

    @Before
    fun open() {
        viewModel = ViewerViewModel(
            engine,
            DocumentSources { error("URIs are not used here") },
            ReadOnlyFiles,
            DocumentHistory.None,
            BitmapPageImageFactory,
            ViewerSettings(BUDGET_BYTES),
        )
        val form = FormColumns.of(listOf(FormsDocument.PAGE_ONE, FormsDocument.PAGE_TWO), FormsDocument.SIGNATURE_FIELDS)
        composeRule.runOnIdle { viewModel.open { form.asSource("forms.pdf") } }
        composeRule.setContent {
            PapricotTheme {
                val state by viewModel.state.collectAsState()
                ViewerScreen(
                    state = state,
                    onOpenClick = {},
                    onPasswordSubmit = {},
                    onPasswordCancel = {},
                    onRetry = {},
                    annotating = annotating,
                    onAnnotatingChange = { change -> annotating = change(annotating) },
                    signingScreens = SigningScreens(picker = { choice = it }),
                )
            }
        }
        await(hasContentDescription(string(R.string.viewer_page_of, 1, 2)))
        composeRule.onNodeWithTag(FILL_BUTTON_TAG).performClick()
        await(hasTestTag(FILL_TOP_BAR_TAG))
    }

    @After
    fun release() {
        hands.liftAll()
        composeRule.runOnIdle { viewModel.closeDocument() }
        composeRule.waitUntil(TIMEOUT_MS) { fake.openSessionCount == 0 && fake.openRenderedPixelsCount == 0 }
        fake.assertNoLeaks()
    }

    @Test
    fun aSignatureGoesInTheMiddleOfTheScreenSelectedAndOneUndoTakesItAway() {
        sign()
        val signature = awaitSignature()
        assertThat(signature.content.text).isEqualTo(string(R.string.viewer_sign_signature))
        assertThat(signature.content.bounds.run { width / height }).isWithin(SHAPE_TOLERANCE).of(RATIO)
        val canvas = composeRule.onNodeWithTag(DOCUMENT_CANVAS_TAG).fetchSemanticsNode().boundsInRoot
        val placed = awaitArea().center
        assertThat(abs(placed.x - canvas.center.x)).isLessThan(canvas.width / 10)
        assertThat(abs(placed.y - canvas.center.y)).isLessThan(canvas.height / 5)

        composeRule.onNodeWithContentDescription(string(R.string.viewer_undo)).performClick()
        composeRule.waitUntil(TIMEOUT_MS) { signatures().isEmpty() }
        composeRule.waitUntilDoesNotExist(hasTestTag(ANNOTATION_MENU_TAG), TIMEOUT_MS)
    }

    @Test
    fun aTapOnAnEmptySignatureFieldPutsTheSignatureInIt() {
        val field = FormsDocument.PAGE_ONE.first { it.isSignable }
        scrollTo(formFieldTag(field.id)).performClick()
        choose()

        val box = runBlocking { sessions.single().formWidgets(PageIndex(0)) }.first { it.id == field.id }.bounds
        assertInside(awaitSignature().content.bounds, box)
    }

    @Test
    fun theDaysDateGoesWithItWhenAskedForAndIsRemembered() {
        ask()
        composeRule.runOnIdle { checkNotNull(choice).onWithDateChange(true) }
        composeRule.waitUntil(TIMEOUT_MS) { choice?.withDate == true }
        assertThat(annotating.signatureDate).isTrue()
        choose(SignatureKind.Initials)

        val (title, date) = awaitSignature().content.text.lines()
        assertThat(title).isEqualTo(string(R.string.viewer_sign_initials))
        assertThat(date).isNotEmpty()
    }

    @Test
    fun choosingNoneChangesNothing() {
        ask()
        composeRule.runOnIdle { checkNotNull(choice).onDismiss() }
        composeRule.waitForIdle()
        assertThat(signatures()).isEmpty()
    }

    @Test
    fun aDragMovesTheSignatureAndACornerResizesItInItsProportions() {
        // Initials, which leave room beside them: at the screen's edge Android takes a drag for its way back.
        sign(SignatureKind.Initials)
        val placed = awaitSignature().content.bounds
        val area = awaitArea()
        hands.new().stroke(FINGER, area.center, area.center + Offset(0f, -area.height * 2))
        val moved = awaitBounds { it.top < placed.top - placed.height }
        assertThat(moved.width).isWithin(TOLERANCE).of(placed.width)
        assertThat(moved.height).isWithin(TOLERANCE).of(placed.height)

        awaitMenu()
        val now = awaitArea { it.top < area.top - area.height }
        val corner = now.bottomRight + Offset(CORNER_OUTSET, CORNER_OUTSET)
        // Straight across: the height follows.
        hands.new().stroke(FINGER, corner, corner + Offset(now.width / 4, 0f))
        val larger = awaitBounds { it.width > placed.width * 1.1f }
        assertThat(larger.width / larger.height).isWithin(SHAPE_TOLERANCE).of(RATIO)
        assertThat(larger.left).isWithin(TOLERANCE).of(moved.left)
        assertThat(larger.top).isWithin(TOLERANCE).of(moved.top)
    }

    @Test
    fun aTapElsewhereGivesTheSelectionUpAndATapOnTheSignatureTakesItAgain() {
        sign()
        awaitMenu()
        composeRule.onNodeWithTag(DOCUMENT_CANVAS_TAG).performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitUntilDoesNotExist(hasTestTag(ANNOTATION_MENU_TAG), TIMEOUT_MS)
        composeRule.onNodeWithContentDescription(string(R.string.viewer_sign_signature)).performClick()
        awaitMenu()

        // Back gives it up too, and only then leaves the mode.
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        val _ = device.pressBack()
        composeRule.waitUntilDoesNotExist(hasTestTag(ANNOTATION_MENU_TAG), TIMEOUT_MS)
        composeRule.onNodeWithTag(FILL_TOP_BAR_TAG).assertExists()
    }

    @Test
    fun besideTheSelectionTheDocumentScrollsAsWithoutIt() {
        sign()
        awaitMenu()
        val area = awaitArea()
        val start = Offset(area.center.x, area.bottom + area.height)
        hands.new().stroke(FINGER, start, start - Offset(0f, area.height * 2))
        composeRule.waitUntil(TIMEOUT_MS) { areas().singleOrNull()?.let { it.top < area.top - area.height / 2 } == true }
        // Scrolled, not moved: it is where it was on the page.
        composeRule.onNodeWithTag(ANNOTATION_MENU_TAG).assertExists()
        assertThat(canRedoOrUndoTwice()).isFalse()
    }

    @Test
    fun flatteningItMakesItPartOfThePage() {
        sign()
        awaitMenu()
        composeRule.onNodeWithContentDescription(string(R.string.viewer_selection_flatten)).performClick()
        composeRule.waitUntil(TIMEOUT_MS) { signatures().isEmpty() }
        composeRule.waitUntilDoesNotExist(hasTestTag(ANNOTATION_MENU_TAG), TIMEOUT_MS)
        composeRule.onNodeWithContentDescription(string(R.string.viewer_undo)).performClick()
        composeRule.waitUntil(TIMEOUT_MS) { signatures().size == 1 }
    }

    /** Whether more than placing the signature can be taken back. */
    private fun canRedoOrUndoTwice(): Boolean = runBlocking {
        val session = sessions.single()
        session.undo()
        session.editState().canUndo
    }

    /** Scrolls until what has [tag] is in the upper half of the screen, clear of the bars; it has no place while it is off the screen. */
    private fun scrollTo(tag: String): SemanticsNodeInteraction {
        await(hasTestTag(tag))
        val canvas = composeRule.onNodeWithTag(DOCUMENT_CANVAS_TAG)
        val height = canvas.fetchSemanticsNode().boundsInRoot.height
        val node = composeRule.onNodeWithTag(tag)
        composeRule.waitUntil(TIMEOUT_MS) {
            val bounds = node.fetchSemanticsNode().boundsInRoot
            (!bounds.isEmpty && bounds.bottom < height / 2).also { isThere ->
                if (!isThere) canvas.performSemanticsAction(SemanticsActions.ScrollBy) { val _ = it(0f, height / 8) }
            }
        }
        composeRule.waitForIdle()
        return node
    }

    private fun ask() {
        choice = null
        composeRule.onNodeWithContentDescription(string(R.string.viewer_sign)).performClick()
        composeRule.waitUntil(TIMEOUT_MS) { choice != null }
    }

    private fun choose(kind: SignatureKind = SignatureKind.Signature) {
        composeRule.waitUntil(TIMEOUT_MS) { choice != null }
        composeRule.runOnIdle { checkNotNull(choice).onChoose(PICTURE, kind) }
    }

    private fun sign(kind: SignatureKind = SignatureKind.Signature) {
        ask()
        choose(kind)
    }

    private fun signatures(): List<Annotation> = runBlocking { sessions.single().annotations(PageIndex(0)) }

    private fun awaitSignature(): Annotation {
        composeRule.waitUntil(TIMEOUT_MS) { signatures().size == 1 }
        awaitMenu()
        return signatures().single()
    }

    private fun awaitBounds(matches: (PageRect) -> Boolean): PageRect {
        composeRule.waitUntil(TIMEOUT_MS) { matches(signatures().single().content.bounds) }
        return signatures().single().content.bounds
    }

    /** Where the signature is on screen, once it [matches]. */
    private fun awaitArea(matches: (Rect) -> Boolean = { true }): Rect {
        composeRule.waitUntil(TIMEOUT_MS) { areas().singleOrNull()?.let(matches) == true }
        return areas().single()
    }

    private fun areas(): List<Rect> = composeRule.onAllNodes(
        hasContentDescription(string(R.string.viewer_sign_signature)) or hasContentDescription(string(R.string.viewer_sign_initials)),
    ).fetchSemanticsNodes().map { it.boundsInRoot }

    private fun awaitMenu() = await(hasTestTag(ANNOTATION_MENU_TAG))

    private fun await(matcher: SemanticsMatcher) = composeRule.waitUntilExactlyOneExists(matcher, TIMEOUT_MS)

    private fun assertInside(inner: PageRect, outer: PageRect) {
        assertThat(inner.left).isAtLeast(outer.left - TOLERANCE)
        assertThat(inner.top).isAtLeast(outer.top - TOLERANCE)
        assertThat(inner.right).isAtMost(outer.right + TOLERANCE)
        assertThat(inner.bottom).isAtMost(outer.bottom + TOLERANCE)
    }

    private fun string(id: Int, vararg args: Any) = context.getString(id, *args)

    private companion object {
        const val WIDTH = 300
        const val HEIGHT = 100
        const val RATIO = 3f
        const val SHAPE_TOLERANCE = 0.05f

        /** In points: a pixel or two. */
        const val TOLERANCE = 1.5f

        /** How far outside the corner a test takes hold of its handle, in pixels. */
        const val CORNER_OUTSET = 8f
        const val TIMEOUT_MS = 10_000L
        const val BUDGET_BYTES = 128L * 1024 * 1024
        val PICTURE = StampPicture(TestPictures.png(WIDTH, HEIGHT, 0x111111), WIDTH, HEIGHT)
    }
}
