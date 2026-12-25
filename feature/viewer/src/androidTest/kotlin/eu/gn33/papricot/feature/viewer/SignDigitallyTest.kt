// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.engine.api.DocumentSigner
import eu.gn33.papricot.core.engine.api.SignatureAppearance
import eu.gn33.papricot.core.model.Certification
import eu.gn33.papricot.core.model.PageSize
import eu.gn33.papricot.core.signing.DocumentToSign
import eu.gn33.papricot.core.signing.SignatureDetails
import eu.gn33.papricot.core.signing.SigningFailedException
import eu.gn33.papricot.core.signing.SigningProblem
import eu.gn33.papricot.core.storage.DocumentHistory
import eu.gn33.papricot.core.storage.DocumentSources
import eu.gn33.papricot.core.testing.engine.FakeDocument
import eu.gn33.papricot.core.testing.engine.FakeDocumentEngine
import eu.gn33.papricot.core.testing.engine.FakePage
import eu.gn33.papricot.core.testing.engine.FormsDocument
import eu.gn33.papricot.core.ui.theme.PapricotTheme
import eu.gn33.papricot.feature.viewer.canvas.DOCUMENT_CANVAS_TAG
import eu.gn33.papricot.feature.viewer.canvas.formFieldTag
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * What leads to signing digitally in Fill & Sign mode, and what the viewer does with the signature
 * (docs/adr/0061-signing-flow.md); the screen in between is the app's.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class SignDigitallyTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Before
    fun checkAccessibility() {
        composeRule.enableAccessibilityChecks()
    }

    /** Makes the screen again from what it saved, as when it turns. */
    private val restoration = StateRestorationTester(composeRule)
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val fake = FakeDocumentEngine()
    private val files = MemoryFiles(File(context.cacheDir, "sign-digitally-test"))
    private val hands = Hands(composeRule)
    private val viewModel = ViewerViewModel(
        fake,
        DocumentSources { error("Only the test opens documents") },
        files,
        DocumentHistory.None,
        BitmapPageImageFactory,
        ViewerSettings(BUDGET_BYTES),
    )

    /** What the app is asked to choose a signature with; null while it is not. */
    private var choice: SignatureChoice? by mutableStateOf(null)

    /** How many times the app was asked to show the screen that signs. */
    private var shown = 0

    @After
    fun release() {
        hands.liftAll()
        composeRule.runOnIdle { viewModel.closeDocument() }
        composeRule.waitUntil(TIMEOUT_MS) { fake.openSessionCount == 0 && fake.openRenderedPixelsCount == 0 }
        files.directory.deleteRecursively()
        fake.assertNoLeaks()
    }

    private fun open(certification: Certification? = null) = open(
        FormColumns.of(listOf(FormsDocument.PAGE_ONE, FormsDocument.PAGE_TWO), FormsDocument.SIGNATURE_FIELDS)
            .copy(signedCount = 0, certification = certification),
    )

    private fun openWithoutFields() = open(FakeDocument(List(2) { FakePage(size = PageSize(WIDTH, HEIGHT)) }))

    private fun open(form: FakeDocument) {
        files.documents[FORM] = ORIGINAL
        val request = object : DocumentRequest {
            override val uri = FORM

            override suspend fun open() = form.asSource("forms.pdf")
        }
        composeRule.runOnIdle { viewModel.open(request) }
        restoration.setContent {
            PapricotTheme {
                val state by viewModel.state.collectAsState()
                ViewerScreen(
                    state = state,
                    onOpenClick = {},
                    onPasswordSubmit = {},
                    onPasswordCancel = {},
                    onRetry = {},
                    signingScreens = SigningScreens(picker = { choice = it }, onDigital = { shown++ }),
                )
            }
        }
        await(hasContentDescription(string(R.string.viewer_page_of, 1, 2)))
        if (form.pages.any { it.widgets.isNotEmpty() }) {
            composeRule.onNodeWithTag(FILL_BUTTON_TAG).performClick()
        } else {
            // A document that is no form has it in the menu.
            composeRule.onNodeWithContentDescription(string(R.string.viewer_more_options)).performClick()
            await(hasText(string(R.string.viewer_fill)))
            composeRule.onNodeWithText(string(R.string.viewer_fill)).performClick()
        }
        await(hasTestTag(FILL_TOP_BAR_TAG))
        composeRule.waitUntil(TIMEOUT_MS) { composeRule.runOnUiThread<Boolean> { showing().file.canSave } }
    }

    private fun showing() = (viewModel.state.value as ViewerUiState.Showing).document

    @Test
    fun aSignatureFieldIsSignedIntoACopyAndTheDocumentStaysAsItWas() {
        open()
        val document = signingTheField()
        val field = showing().contents.fields.widget(0, SIGNATURE.id)
        assertThat(document.width).isEqualTo(checkNotNull(field).bounds.width)
        assertThat(document.canReplaceFile).isTrue()
        assertThat(document.hasUnsavedChanges).isFalse()
        assertThat(document.name).isEqualTo("forms.pdf")

        composeRule.runOnUiThread { runBlocking { checkNotNull(document.preview(LOOK, 1f)).close() } }
        assertThat(signing { document.sign(DETAILS, SIGNER) }).isNull()
        // Nothing went anywhere yet.
        assertThat(files.documents.keys).containsExactly(FORM)
        assertThat(files.directory.list()).hasLength(1)
        assertThat(signing { document.saveCopy(COPY) }).isNull()

        assertThat(files.documents.getValue(COPY)).isNotEmpty()
        assertThat(files.documents.getValue(FORM)).isEqualTo(ORIGINAL)
        assertThat(files.directory.list()).isEmpty()
    }

    @Test
    fun theFileItselfIsReplacedUnlessAnotherAppChangedIt() {
        open()
        val document = signingTheField()
        files.documents[FORM] = ORIGINAL + 1
        assertThat(signing { document.sign(DETAILS, SIGNER) }).isNull()
        assertThat(signing { document.saveAsFile() }).isEqualTo(SigningProblem.FileChanged)
        assertThat(files.documents.getValue(FORM)).isEqualTo(ORIGINAL + 1)

        files.documents[FORM] = ORIGINAL
        assertThat(signing { document.saveAsFile() }).isNull()
        assertThat(files.documents.getValue(FORM)).isNotEqualTo(ORIGINAL)
        assertThat(files.directory.list()).isEmpty()
    }

    @Test
    fun aKeyThatDoesNotSignAndAFileThatCannotBeWrittenLeaveEverythingAsItWas() {
        open()
        val document = signingTheField()
        val refusing = object : DocumentSigner by SIGNER {
            override fun sign(digest: ByteArray): ByteArray = throw SigningFailedException(IllegalStateException("Locked"))
        }
        assertThat(signing { document.sign(DETAILS, refusing) }).isEqualTo(SigningProblem.KeyRefused)
        assertThat(files.directory.list()).isEmpty()

        assertThat(signing { document.sign(DETAILS, SIGNER) }).isNull()
        files.failWrites = true
        assertThat(signing { document.saveCopy(COPY) }).isEqualTo(SigningProblem.NotWritten)
        composeRule.runOnUiThread { document.forget() }
        assertThat(files.directory.list()).isEmpty()
        assertThat(files.documents.keys).containsExactly(FORM)
    }

    @Test
    fun whereThereIsNoFieldABoxIsDrawnForTheSignature() {
        openWithoutFields()
        askForABox()
        val canvas = composeRule.onNodeWithTag(DOCUMENT_CANVAS_TAG).fetchSemanticsNode().boundsInRoot
        val from = canvas.center - Offset(canvas.width / 4, canvas.height / 8)
        hands.new().stroke(FINGER, from, canvas.center + Offset(canvas.width / 4, canvas.height / 8))
        composeRule.waitUntil(TIMEOUT_MS) { shown == 1 }

        val document = checkNotNull(viewModel.state.value.toSign)
        val page = showing().pageSizes.first()
        assertThat(document.width).isWithin(page.width * TOLERANCE).of(page.width / 2)
        assertThat(document.width / document.height).isWithin(SHAPE_TOLERANCE).of(canvas.width * 2 / canvas.height)
        composeRule.waitUntilDoesNotExist(hasTestTag(SIGNING_BOX_BAR_TAG), TIMEOUT_MS)
        assertThat(signing { document.sign(DETAILS, SIGNER) }).isNull()
        composeRule.runOnUiThread { document.forget() }
    }

    @Test
    fun aBoxTooSmallToReadGetsRoomAndOneIsPlacedForWhoeverCannotDraw() {
        openWithoutFields()
        askForABox()
        val middle = composeRule.onNodeWithTag(DOCUMENT_CANVAS_TAG).fetchSemanticsNode().boundsInRoot.center
        hands.new().stroke(FINGER, middle, middle + Offset(SMALL_DRAG, SMALL_DRAG))
        composeRule.waitUntil(TIMEOUT_MS) { shown == 1 }
        val drawn = checkNotNull(viewModel.state.value.toSign)
        assertThat(drawn.width).isAtLeast(LEAST_WIDTH)
        assertThat(drawn.height).isAtLeast(LEAST_HEIGHT)

        askForABox()
        composeRule.onNodeWithContentDescription(string(R.string.viewer_sign_box_middle_label)).performClick()
        composeRule.waitUntil(TIMEOUT_MS) { shown == 2 }
        // As wide as the page has room for.
        assertThat(checkNotNull(viewModel.state.value.toSign).width).isWithin(1f).of(showing().pageSizes.first().width)
    }

    @Test
    fun leavingTheBoxSignsNothingAndStaysInTheMode() {
        openWithoutFields()
        askForABox()
        composeRule.onNodeWithContentDescription(string(R.string.viewer_sign_box_cancel)).performClick()
        composeRule.waitUntilDoesNotExist(hasTestTag(SIGNING_BOX_BAR_TAG), TIMEOUT_MS)

        askForABox()
        val _ = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation()).pressBack()
        composeRule.waitUntilDoesNotExist(hasTestTag(SIGNING_BOX_BAR_TAG), TIMEOUT_MS)
        composeRule.onNodeWithTag(FILL_TOP_BAR_TAG).assertExists()
        assertThat(shown).isEqualTo(0)
        assertThat(viewModel.state.value.toSign).isNull()
    }

    @Test
    fun theBoxIsStillAskedForWhenTheScreenIsMadeAgain() {
        openWithoutFields()
        askForABox()
        restoration.emulateSavedInstanceStateRestore()
        await(hasTestTag(SIGNING_BOX_BAR_TAG))
        composeRule.onNodeWithContentDescription(string(R.string.viewer_sign_box_middle_label)).performClick()
        composeRule.waitUntil(TIMEOUT_MS) { shown == 1 }
    }

    @Test
    fun aCertifiedDocumentIsSignedOnlyInItsOwnFields() {
        open(Certification.Forms)
        askFor(string(R.string.viewer_sign))
        assertThat(checkNotNull(choice).onDigital).isNull()
        composeRule.runOnIdle { checkNotNull(choice).onDismiss() }
        val _ = signingTheField()
    }

    @Test
    fun oneThatAllowsNoChangesIsNotSignedAtAll() {
        open(Certification.NoChanges)
        choice = null
        scrollToField().performClick()
        composeRule.waitUntil(TIMEOUT_MS) { choice != null }
        assertThat(checkNotNull(choice).onDigital).isNull()
    }

    /** Runs [action] as the app does, on the main thread, which it leaves by itself. */
    private fun signing(action: suspend () -> SigningProblem?): SigningProblem? = runBlocking(Dispatchers.Main) { action() }

    private fun signingTheField(): DocumentToSign {
        choice = null
        val before = shown
        scrollToField().performClick()
        composeRule.waitUntil(TIMEOUT_MS) { choice != null }
        composeRule.runOnIdle { checkNotNull(checkNotNull(choice).onDigital)() }
        composeRule.waitUntil(TIMEOUT_MS) { shown == before + 1 }
        return checkNotNull(viewModel.state.value.toSign)
    }

    private fun askForABox() {
        askFor(string(R.string.viewer_sign))
        composeRule.runOnIdle { checkNotNull(checkNotNull(choice).onDigital)() }
        await(hasTestTag(SIGNING_BOX_BAR_TAG))
    }

    private fun askFor(button: String) {
        choice = null
        composeRule.onNodeWithContentDescription(button).performClick()
        composeRule.waitUntil(TIMEOUT_MS) { choice != null }
    }

    /** The signature field, scrolled to the upper half of the screen, clear of the bars. */
    private fun scrollToField(): SemanticsNodeInteraction {
        val tag = formFieldTag(SIGNATURE.id)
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

    private fun await(matcher: SemanticsMatcher) = composeRule.waitUntilExactlyOneExists(matcher, TIMEOUT_MS)

    private fun string(id: Int, vararg args: Any) = context.getString(id, *args)

    private companion object {
        const val TIMEOUT_MS = 10_000L
        const val BUDGET_BYTES = 128L * 1024 * 1024
        const val FORM = "content://test/forms.pdf"
        const val COPY = "content://test/signed.pdf"
        const val TOLERANCE = 0.05f
        const val SHAPE_TOLERANCE = 0.3f

        /** In pixels: a drag all the same. */
        const val SMALL_DRAG = 60f

        /** In points, a rounding less than the sizes the app gives a box at the least. */
        const val LEAST_WIDTH = 71.99f
        const val LEAST_HEIGHT = 27.99f

        /** The page without fields, in points: of about a phone's shape. */
        const val WIDTH = 150f
        const val HEIGHT = 260f
        val ORIGINAL = "as it was".encodeToByteArray()
        val SIGNATURE = FormsDocument.PAGE_ONE.first { it.isSignable }
        val LOOK = SignatureAppearance(null, listOf("Ana Pop"))
        val DETAILS = SignatureDetails("Ana Pop", "I approve", "Cluj", LOOK)
        val SIGNER = object : DocumentSigner {
            override val maxBytes = 64

            override fun sign(digest: ByteArray): ByteArray = digest
        }
    }
}
