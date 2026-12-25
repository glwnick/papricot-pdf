// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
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
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.waitUntilAtLeastOneExists
import androidx.compose.ui.test.waitUntilExactlyOneExists
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.engine.api.DocumentSignature
import eu.gn33.papricot.core.engine.api.DocumentSignatureReading
import eu.gn33.papricot.core.engine.api.LaterChanges
import eu.gn33.papricot.core.engine.api.SignatureClaims
import eu.gn33.papricot.core.engine.api.SignatureFormat
import eu.gn33.papricot.core.engine.api.SignedBytes
import eu.gn33.papricot.core.model.Certification
import eu.gn33.papricot.core.signing.CertificateTrust
import eu.gn33.papricot.core.signing.CheckedSignature
import eu.gn33.papricot.core.signing.SignatureChecks
import eu.gn33.papricot.core.signing.SignatureIntegrity
import eu.gn33.papricot.core.signing.Timestamp
import eu.gn33.papricot.core.storage.DocumentHistory
import eu.gn33.papricot.core.storage.DocumentSources
import eu.gn33.papricot.core.testing.engine.FakeDocument
import eu.gn33.papricot.core.testing.engine.FakeDocumentEngine
import eu.gn33.papricot.core.testing.engine.FormsDocument
import eu.gn33.papricot.core.testing.engine.SmokeDocument
import eu.gn33.papricot.core.testing.engine.TestCertificates
import eu.gn33.papricot.core.ui.theme.PapricotTheme
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.IOException
import java.security.cert.X509Certificate
import java.time.Instant

/** What a signed document says when it opens, and the panel with each signature (docs/adr/0062-signature-validation.md). */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class SignaturesPanelTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    /** Ana Pop's certificate and those that vouch for it. */
    private val chain = TestCertificates.load(instrumentation.context.assets.open(TestCertificates.LEGACY)).second

    /** Says of every document what the test wants. */
    private class Checks(var said: List<CheckedSignature>) : SignatureChecks {
        val trusted = mutableListOf<X509Certificate>()
        var isFull = false

        /** What stops them being checked, if anything. */
        var failure: Exception? = null

        override suspend fun check(document: DocumentSignatureReading) = failure?.let { throw it } ?: said

        override suspend fun trust(certificate: X509Certificate) {
            if (isFull) throw IOException("No room")
            trusted += certificate
            said = said.map { CheckedSignature(it.signature, it.integrity, it.chain, CertificateTrust.ByUser, it.timestamp) }
        }
    }

    private val checks = Checks(emptyList())
    private val restoration = StateRestorationTester(composeRule)
    private val viewModel = ViewerViewModel(
        FakeDocumentEngine(),
        DocumentSources { error("URIs are not used here") },
        ReadOnlyFiles,
        DocumentHistory.None,
        BitmapPageImageFactory,
        ViewerSettings(BUDGET_BYTES, signatures = checks),
    )

    @Before
    fun checkAccessibility() {
        composeRule.enableAccessibilityChecks()
    }

    @After
    fun close() = composeRule.runOnIdle { viewModel.closeDocument() }

    private fun text(id: Int, vararg values: Any) = context.getString(id, *values)

    private fun signature(
        trust: CertificateTrust = CertificateTrust.BySystem,
        integrity: SignatureIntegrity = SignatureIntegrity.Intact,
        later: LaterChanges = LaterChanges.None,
        claims: SignatureClaims = SignatureClaims(),
        timestamp: Timestamp? = null,
    ): CheckedSignature {
        val read = DocumentSignature("Signature", SignatureFormat.Cms, byteArrayOf(1), SignedBytes(1, 2, 3), later, claims)
        val known = if (integrity == SignatureIntegrity.Unreadable) emptyList() else chain
        return CheckedSignature(read, integrity, known, trust, timestamp)
    }

    private fun open(vararg signatures: CheckedSignature, content: FakeDocument = SmokeDocument.fake, isWide: Boolean = false) {
        checks.said = signatures.toList()
        val document = content.copy(signatureCount = signatures.size, signedCount = signatures.size)
        composeRule.runOnIdle { viewModel.open { document.asSource("contract.pdf") } }
        restoration.setContent {
            PapricotTheme {
                val state by viewModel.state.collectAsState()
                val screen = @Composable {
                    ViewerScreen(
                        state,
                        onOpenClick = {},
                        onPasswordSubmit = {},
                        onPasswordCancel = {},
                        onRetry = {}
                    )
                }
                if (isWide) TestWindow(1000.dp, 600.dp, exact = true, screen) else screen()
            }
        }
        composeRule.waitUntilExactlyOneExists(
            hasContentDescription(text(R.string.viewer_page_of, 1, content.pages.size)),
            TIMEOUT_MS,
        )
    }

    private fun await(text: String): SemanticsNodeInteraction {
        composeRule.waitUntilAtLeastOneExists(hasText(text), TIMEOUT_MS)
        return composeRule.onNodeWithText(text)
    }

    /** Opens the panel from the notice that says [notice]. */
    private fun openPanel(notice: Int) {
        await(text(notice)).assertIsDisplayed()
        composeRule.onNodeWithText(text(R.string.viewer_signed_action)).performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(SIGNATURES_TAG), TIMEOUT_MS)
    }

    private fun scrolledTo(text: String): SemanticsNodeInteraction {
        composeRule.onNode(hasTestTag(SIGNATURES_TAG)).performScrollToNode(hasText(text))
        return composeRule.onNodeWithText(text)
    }

    @Test
    fun aNoticeStaysOverTheDocumentAndOffThePanelBesideIt() {
        open(signature(), content = FormsDocument.fake, isWide = true)
        await(text(R.string.viewer_signed_valid))
        // Beyond the screen of a phone, where nothing can be touched.
        composeRule.onNodeWithText(text(R.string.viewer_signed_action)).performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitUntilExactlyOneExists(hasTestTag(SIGNATURES_TAG), TIMEOUT_MS)

        await(text(R.string.viewer_form_notice))
        val action = composeRule.onNodeWithText(text(R.string.viewer_form_notice_action)).getUnclippedBoundsInRoot()
        val panel = composeRule.onNodeWithTag(SIGNATURES_TAG).getUnclippedBoundsInRoot()
        // Its action and, after it, the button that closes it.
        assertThat((action.right + 48.dp).value).isAtMost(panel.left.value)
    }

    @Test
    fun signaturesOfAFileThatIsGoneAreNotForeverBeingChecked() = assertUnreadable(IOException("Gone"))

    @Test
    fun signaturesTheEngineRefusesToReadAreNotForeverBeingChecked() = assertUnreadable(IllegalStateException("Refused"))

    private fun assertUnreadable(failure: Exception) {
        checks.failure = failure
        open(signature())
        val shown = (viewModel.state.value as ViewerUiState.Showing).document
        composeRule.waitUntil(TIMEOUT_MS) { shown.contents.signatures.isUnreadable && !shown.signaturesUntold }
    }

    @Test
    fun aValidSignatureSaysWhatWasCheckedAndWhatWasNot() {
        val claims = SignatureClaims(reason = "I approve", location = "Cluj", time = "D:20261224")
        open(signature(claims = claims))
        openPanel(R.string.viewer_signed_valid)

        composeRule.onNodeWithText("Ana Pop", substring = true).assertIsDisplayed()
        scrolledTo(text(R.string.viewer_signature_document_intact)).assertExists()
        scrolledTo(text(R.string.viewer_signature_later_none)).assertExists()
        scrolledTo(text(R.string.viewer_signature_who_system)).assertExists()
        scrolledTo("I approve").assertExists()
        scrolledTo("Cluj").assertExists()
        // The time is only the signer's word.
        composeRule.onNodeWithText(text(R.string.viewer_signature_time_stated, "").trim(), substring = true).assertExists()
        composeRule.onNodeWithText(text(R.string.viewer_certificate_trust)).assertDoesNotExist()
        scrolledTo(text(R.string.viewer_signatures_limits)).assertExists()
    }

    @Test
    fun anUnknownSignerCanBeTrusted() {
        open(signature(CertificateTrust.Unknown))
        openPanel(R.string.viewer_signed_not_trusted)
        scrolledTo(text(R.string.viewer_signature_who_unknown)).assertExists()

        checks.isFull = true
        trust()
        await(text(R.string.viewer_certificate_trust_lost)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(eu.gn33.papricot.core.ui.R.string.ui_ok)).performClick()

        checks.isFull = false
        trust()
        scrolledTo(text(R.string.viewer_signature_who_user)).assertExists()
        assertThat(checks.trusted).containsExactly(chain.first())
        composeRule.onNodeWithText(text(R.string.viewer_certificate_trust)).assertDoesNotExist()
    }

    @Test
    fun theQuestionWhetherToTrustOutlivesATurnOfTheScreen() {
        open(signature(CertificateTrust.Unknown))
        openPanel(R.string.viewer_signed_not_trusted)
        scrolledTo(text(R.string.viewer_certificate_trust)).performClick()
        await(text(R.string.viewer_certificate_trust_title)).assertIsDisplayed()

        restoration.emulateSavedInstanceStateRestore()

        await(text(R.string.viewer_certificate_trust_title)).assertIsDisplayed()
        composeRule.onNodeWithText(text(R.string.viewer_certificate_trust_confirm)).performClick()
        composeRule.runOnIdle { assertThat(checks.trusted).containsExactly(chain.first()) }
    }

    @Test
    fun aSignedFormSaysWhatCameOfItsSignaturesBeforeThatItCanBeFilledIn() {
        open(signature(later = LaterChanges.Other), content = FormsDocument.fake)
        await(text(R.string.viewer_signed_changed)).assertIsDisplayed()
        composeRule.onNodeWithText(text(R.string.viewer_form_notice)).assertDoesNotExist()
        composeRule.onNodeWithText(text(R.string.viewer_signed_action)).performClick()
        await(text(R.string.viewer_form_notice)).assertExists()
    }

    private fun trust() {
        composeRule.onNodeWithText(text(R.string.viewer_certificate_trust)).performClick()
        await(text(R.string.viewer_certificate_trust_title)).assertIsDisplayed()
        composeRule.onNodeWithText(text(R.string.viewer_certificate_trust_confirm)).performClick()
        composeRule.waitForIdle()
    }

    @Test
    fun changesAfterSigningAreToldWithWhatTheSignerAllowed() {
        val claims = SignatureClaims(certification = Certification.NoChanges)
        open(signature(later = LaterChanges.Forms, claims = claims))
        openPanel(R.string.viewer_signed_changed)
        val changes = text(R.string.viewer_signature_later_forms) + " " + text(R.string.viewer_signature_later_forbidden)
        scrolledTo(changes).assertExists()
        scrolledTo(text(R.string.viewer_signature_allows_nothing)).assertExists()
    }

    @Test
    fun severalSignaturesOpenOneByOneAndTheWorstIsToldFirst() {
        val named = SignatureClaims(name = "Someone")
        open(
            signature(),
            signature(integrity = SignatureIntegrity.Broken),
            signature(integrity = SignatureIntegrity.Unreadable, claims = named)
        )
        openPanel(R.string.viewer_signed_invalid)

        composeRule.onNodeWithText(text(R.string.viewer_signature_valid), substring = true).assertExists()
        composeRule.onNodeWithText(text(R.string.viewer_signature_document_broken)).assertDoesNotExist()
        composeRule.onNodeWithText(text(R.string.viewer_signature_invalid), substring = true).performClick()
        scrolledTo(text(R.string.viewer_signature_document_broken)).assertExists()
        // Nothing is said of a time or changes where nothing is known of either.
        composeRule.onNodeWithText(text(R.string.viewer_signature_later)).assertDoesNotExist()

        scrolledTo("Someone").performClick()
        scrolledTo(text(R.string.viewer_signature_document_unreadable)).assertExists()
    }

    @Test
    fun aTimestampIsNamedWithWhoStatesIt() {
        val stamp = Timestamp(Instant.parse("2026-12-24T12:00:00Z"), chain.last(), CertificateTrust.Unknown)
        open(signature(timestamp = stamp))
        openPanel(R.string.viewer_signed_valid)
        val service = SignatureWords(context).facts(checks.said.single()).single { it.label == R.string.viewer_signature_time }.value
        assertThat(service).contains(text(R.string.viewer_signature_time_stamped_unknown, "", "").substringAfterLast(" "))
        scrolledTo(service).assertExists()
    }

    @Test
    fun aDocumentWithoutSignaturesSaysNothingOfThem() {
        open()
        composeRule.onNodeWithContentDescription(text(R.string.viewer_more_options)).performClick()
        composeRule.onNodeWithText(text(R.string.viewer_signatures)).assertDoesNotExist()
        composeRule.onNodeWithText(text(R.string.viewer_annotations)).assertIsDisplayed()
    }

    private companion object {
        const val BUDGET_BYTES = 64L * 1024 * 1024
        const val TIMEOUT_MS = 5_000L
    }
}
