// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.sign

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.engine.api.DocumentSigner
import eu.gn33.papricot.core.engine.api.DocumentSigning
import eu.gn33.papricot.core.engine.api.RenderedPixels
import eu.gn33.papricot.core.engine.api.SignatureAppearance
import eu.gn33.papricot.core.signing.CertificateStore
import eu.gn33.papricot.core.signing.DocumentToSign
import eu.gn33.papricot.core.signing.ImportResult
import eu.gn33.papricot.core.signing.SignatureDetails
import eu.gn33.papricot.core.signing.SigningProblem
import eu.gn33.papricot.core.storage.KeystoreVaultKeys
import eu.gn33.papricot.core.storage.SignatureKind
import eu.gn33.papricot.core.storage.SignatureVault
import eu.gn33.papricot.core.storage.StampPicture
import eu.gn33.papricot.core.testing.engine.TestCertificates
import eu.gn33.papricot.core.testing.engine.TestPictures
import eu.gn33.papricot.core.ui.theme.PapricotTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import eu.gn33.papricot.core.ui.R as UiR

/** The screen that signs a document (docs/adr/0061-signing-flow.md), on a real store of certificates. */
@RunWith(AndroidJUnit4::class)
class SignDocumentScreenTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val folder = File(context.cacheDir, "sign-document-test")
    private val store = CertificateStore(context, folder, prefix = "sign-document-test-")
    private val viewModel = SignDocumentViewModel(store)
    private val signatures = SignaturesViewModel(SignatureVault(File(folder, "vault"), KeystoreVaultKeys("sign-document-test")))
    private val document = TestDocumentToSign()

    /** Where the screen led, last. */
    private var led: String? by mutableStateOf(null)

    @Before
    fun checkAccessibility() {
        composeRule.enableAccessibilityChecks()
    }

    @After
    fun clear() {
        runBlocking { store.clear() }
        folder.deleteRecursively()
    }

    private fun show() {
        composeRule.setContent {
            PapricotTheme {
                SignDocumentRoute(
                    document,
                    viewModel,
                    signatures,
                    SignDocumentNavigation(
                        back = { led = "back" },
                        certificates = { led = "certificates" },
                        newSignature = { led = "new signature" },
                        done = { led = "done $it" },
                    ),
                )
            }
        }
        await(text(R.string.sign_document_as))
    }

    private fun import(asset: String) = runBlocking {
        val bytes = instrumentation.context.assets.open(asset).use { it.readBytes() }
        assertThat(store.import(bytes, TestCertificates.PASSWORD.toCharArray())).isInstanceOf(ImportResult.Imported::class.java)
    }

    private fun text(id: Int, vararg values: Any) = context.getString(id, *values)

    private fun await(text: String, substring: Boolean = false): SemanticsNodeInteraction {
        composeRule.waitUntil(TIMEOUT_MS) {
            composeRule.onAllNodes(hasText(text, substring = substring)).fetchSemanticsNodes().isNotEmpty()
        }
        return composeRule.onNodeWithText(text, substring = substring)
    }

    private fun scrolledTo(text: String): SemanticsNodeInteraction {
        composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(text))
        return composeRule.onNodeWithText(text)
    }

    private fun awaitLed(to: String) = composeRule.waitUntil(TIMEOUT_MS) { led == to }

    @Test
    fun withoutACertificateTheWaysToGetOneAreATapAway() {
        show()
        scrolledTo(text(R.string.sign_document_copy)).assertIsNotEnabled()
        scrolledTo(text(R.string.sign_document_certificate_choose)).performClick()
        awaitLed("certificates")
    }

    @Test
    fun theFileIsSignedAsThePreviewShows() {
        import(TestCertificates.RSA)
        document.hasUnsavedChanges = true
        show()
        await("Ana Pop")
        scrolledTo(text(R.string.sign_document_reason)).performTextInput("I approve ")
        scrolledTo(text(R.string.sign_document_location)).performTextInput("Cluj")
        composeRule.waitUntil(TIMEOUT_MS) { document.previewed?.lines?.size == 4 }
        scrolledTo(text(R.string.sign_document_unsaved)).assertIsDisplayed()

        scrolledTo(text(R.string.sign_document_file)).assertIsEnabled().performClick()
        awaitLed("done null")
        val signed = checkNotNull(document.signed)
        assertThat(signed.signerName).isEqualTo("Ana Pop")
        assertThat(signed.reason).isEqualTo("I approve")
        assertThat(signed.location).isEqualTo("Cluj")
        assertThat(signed.look.lines.first()).isEqualTo("Ana Pop")
        assertThat(signed.look.lines.drop(2)).containsExactly(
            text(R.string.sign_document_line_reason, "I approve"),
            text(R.string.sign_document_line_location, "Cluj"),
        ).inOrder()
        assertThat(checkNotNull(document.signature).size).isGreaterThan(1000)
        assertThat(document.saves).containsExactly("the file")
    }

    @Test
    fun aHandwrittenSignatureGoesBesideTheNameAndCanBeLeftOutAgain() {
        import(TestCertificates.EC)
        show()
        scrolledTo(text(R.string.sign_document_picture)).performClick()
        await(text(R.string.sign_choose_title))
        composeRule.onNodeWithText(text(R.string.sign_with_date)).assertDoesNotExist()
        composeRule.onNodeWithText(text(R.string.sign_digitally)).assertDoesNotExist()
        composeRule.runOnUiThread { signatures.made = MadeSignature(PICTURE, SignatureKind.Signature) }
        composeRule.waitUntil(TIMEOUT_MS) { document.previewed?.picture != null }

        scrolledTo(text(R.string.sign_document_picture)).performClick()
        composeRule.waitUntil(TIMEOUT_MS) { document.previewed?.picture == null }
    }

    @Test
    fun anotherCertificateIsChosenFromTheListButNotOneThatExpired() {
        import(TestCertificates.EXPIRED)
        import(TestCertificates.RSA)
        import(TestCertificates.EC)
        show()
        // The newest that counts now.
        await("Dan Stan").performClick()
        await(text(R.string.sign_document_certificate_manage))
        val expired = hasText(text(R.string.sign_certificate_expired, "").trim(), substring = true) and isSelectable()
        composeRule.onNode(expired).assertIsNotEnabled()
        composeRule.onNode(hasText("Ana Pop") and isSelectable() and isEnabled()).performClick()
        await("Ana Pop")
        composeRule.onNodeWithText(text(R.string.sign_document_certificate_manage)).assertDoesNotExist()
        composeRule.onNodeWithText("Dan Stan").assertDoesNotExist()
    }

    @Test
    fun whatGoesWrongIsSaidAndTheScreenStays() {
        import(TestCertificates.RSA)
        document.problem = SigningProblem.KeyRefused
        document.canReplaceFile = false
        show()
        await("Ana Pop")
        composeRule.onNodeWithText(text(R.string.sign_document_file)).assertDoesNotExist()
        scrolledTo(text(R.string.sign_document_copy)).performClick()
        await(text(R.string.sign_problem_key)).assertIsDisplayed()
        assertThat(led).isNull()
        assertThat(document.saves).isEmpty()
        scrolledTo(text(R.string.sign_document_copy)).assertIsEnabled()

        composeRule.onNodeWithContentDescription(context.getString(UiR.string.ui_back)).performClick()
        awaitLed("back")
    }

    private companion object {
        const val TIMEOUT_MS = 10_000L
        val PICTURE = StampPicture(TestPictures.png(300, 100, 0x111111), 300, 100)
    }
}

/** A document that is signed in memory, unless there is a [problem]. */
private class TestDocumentToSign : DocumentToSign {
    override val name = "contract.pdf"
    override val width = 200f
    override val height = 64f
    override var canReplaceFile = true
    override var hasUnsavedChanges = false
    var problem: SigningProblem? = null

    /** The look previewed last, and what the document was signed with. */
    @Volatile
    var previewed: SignatureAppearance? = null
    var signed: SignatureDetails? = null
    var signature: ByteArray? = null
    val saves = mutableListOf<String>()

    override suspend fun preview(look: SignatureAppearance, zoom: Float): RenderedPixels {
        previewed = look
        val region = DocumentSigning.previewRegion(width, height, zoom)
        return object : RenderedPixels {
            override val width = region.width
            override val height = region.height
            override val rowBytes = region.width * Int.SIZE_BYTES
            override val pixels: ByteBuffer = ByteBuffer.allocate(rowBytes * region.height)

            override fun close() = Unit
        }
    }

    override suspend fun sign(details: SignatureDetails, signer: DocumentSigner): SigningProblem? {
        if (problem != null) return problem
        signed = details
        signature = withContext(Dispatchers.IO) { signer.sign(ByteArray(32)) }
        return null
    }

    override suspend fun saveAsFile(): SigningProblem? = null.also { saves += "the file" }

    override suspend fun saveCopy(uri: String): SigningProblem? = null.also { saves += uri }

    override fun forget() = Unit
}
