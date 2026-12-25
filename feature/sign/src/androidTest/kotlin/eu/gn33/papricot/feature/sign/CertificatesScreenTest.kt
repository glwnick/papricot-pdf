// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.sign

import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.signing.CertificateStore
import eu.gn33.papricot.core.signing.TrustedCertificates
import eu.gn33.papricot.core.signing.subjectName
import eu.gn33.papricot.core.testing.engine.TestCertificates
import eu.gn33.papricot.core.ui.theme.PapricotTheme
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** The certificates screens on a real store: importing a file, making one, their details, and deleting them. */
@RunWith(AndroidJUnit4::class)
class CertificatesScreenTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val folder = File(context.cacheDir, "certificates-screen-test")
    private val store = CertificateStore(context, folder, prefix = "certificates-screen-test-")
    private val trusted = TrustedCertificates(File(folder, "trusted"))
    private val viewModel = CertificatesViewModel(store, trusted)

    /** The id of the certificate shown, "" for the list, null for the screen that makes one. */
    private var place: String? by mutableStateOf("")

    @Before
    fun checkAccessibility() {
        composeRule.enableAccessibilityChecks()
        composeRule.setContent {
            PapricotTheme {
                when (val id = place) {
                    "" -> CertificatesRoute(viewModel, onBack = {}, onOpen = { place = it }, onMake = { place = null })
                    null -> NewCertificateRoute(viewModel, onBack = { place = "" }, onMade = { place = "" })
                    else -> CertificateRoute(viewModel, id, onBack = { place = "" })
                }
            }
        }
        await(text(R.string.sign_certificates_about))
    }

    @After
    fun clear() {
        runBlocking { store.clear() }
        folder.deleteRecursively()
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

    private fun pick(name: String, bytes: ByteArray) {
        folder.mkdirs()
        val file = File(folder, name).also { it.writeBytes(bytes) }
        composeRule.runOnUiThread { viewModel.import(context.contentResolver, Uri.fromFile(file)) }
    }

    private fun asset(name: String) = instrumentation.context.assets.open(name).use { it.readBytes() }

    private fun answer(password: String) {
        composeRule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextInput(password)
        composeRule.onNodeWithText(text(R.string.sign_certificate_password_import)).assertIsEnabled().performClick()
    }

    @Test
    fun aFileIsImportedOnceItsPasswordIsRightAndDeletedAfterAsking() {
        pick("ana.p12", asset(TestCertificates.RSA))
        await(text(R.string.sign_certificate_password_title)).assertIsDisplayed()
        composeRule.onNodeWithText(text(R.string.sign_certificate_password_import)).assertIsNotEnabled()

        answer("wrong")
        await(text(R.string.sign_certificate_password_wrong)).assertIsDisplayed()
        assertThat(store.count.value).isEqualTo(0)
        answer(TestCertificates.PASSWORD)

        await("Ana Pop").assertIsDisplayed()
        composeRule.onNodeWithText(text(R.string.sign_certificate_password_title)).assertDoesNotExist()
        composeRule.onNodeWithText(text(R.string.sign_certificate_from, "Papricot Test Authority"), substring = true).performClick()

        await(text(R.string.sign_certificate_title))
        scrolledTo(text(R.string.sign_certificate_key_rsa, 2048)).assertIsDisplayed()
        scrolledTo(text(R.string.sign_certificate_place_app)).assertIsDisplayed()
        scrolledTo(text(R.string.sign_certificate_delete)).performClick()
        await(text(R.string.sign_certificate_delete_imported)).assertIsDisplayed()
        composeRule.onNode(hasText(text(R.string.sign_delete)) and hasAnyAncestor(isDialog())).performClick()

        await(text(R.string.sign_certificates_about))
        composeRule.onNodeWithText("Ana Pop").assertDoesNotExist()
        composeRule.waitUntil(TIMEOUT_MS) { store.count.value == 0 }
    }

    @Test
    fun filesThatCannotSignSayWhy() {
        pick("notes.p12", "Not a certificate".encodeToByteArray())
        await(text(R.string.sign_certificate_not_one)).assertIsDisplayed()

        pick("huge.p12", ByteArray(2 * 1024 * 1024))
        await(text(R.string.sign_certificate_unreadable)).assertIsDisplayed()

        composeRule.runOnUiThread { viewModel.addFromAndroid("no such certificate") }
        await(text(R.string.sign_certificate_unsupported)).assertIsDisplayed()
        assertThat(store.count.value).isEqualTo(0)
    }

    @Test
    fun someoneElsesCertificateIsTrustedFromItsFileUntilRemoved() {
        fun trust(name: String, bytes: ByteArray) {
            folder.mkdirs()
            val file = File(folder, name).also { it.writeBytes(bytes) }
            composeRule.runOnUiThread { viewModel.trust(context.contentResolver, Uri.fromFile(file)) }
        }
        trust("notes.cer", "Not a certificate".encodeToByteArray())
        await(text(R.string.sign_trusted_not_one)).assertIsDisplayed()

        trust("root.pem", asset("${TestCertificates.FOLDER}/root.pem"))
        await(text(R.string.sign_trusted_added)).assertIsDisplayed()
        assertThat(runBlocking { trusted.all() }).hasSize(1)
        // The user's own are others.
        assertThat(store.count.value).isEqualTo(0)

        val name = runBlocking { trusted.all() }.single().subjectName.shown
        val remove = hasContentDescription(text(R.string.sign_trusted_remove, name))
        composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(remove)
        composeRule.onNode(remove).performClick()
        await(text(R.string.sign_trusted_removed)).assertIsDisplayed()
        composeRule.onNode(remove).assertDoesNotExist()
        composeRule.onNodeWithText(context.getString(eu.gn33.papricot.core.ui.R.string.ui_undo)).performClick()
        composeRule.waitUntil(TIMEOUT_MS) { composeRule.onAllNodes(remove).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test
    fun leavingThePasswordKeepsNothing() {
        pick("ana.p12", asset(TestCertificates.LEGACY))
        await(text(R.string.sign_certificate_password_title))
        composeRule.onNodeWithText(context.getString(eu.gn33.papricot.core.ui.R.string.ui_cancel)).performClick()
        composeRule.onNodeWithText(text(R.string.sign_certificate_password_title)).assertDoesNotExist()
        assertThat(store.count.value).isEqualTo(0)
        composeRule.onNodeWithText(text(R.string.sign_certificates_yours)).assertDoesNotExist()
    }

    @Test
    fun aCertificateIsMadeForOneself() {
        scrolledTo(text(R.string.sign_certificate_make)).performClick()
        await(text(R.string.sign_certificate_new_title))
        composeRule.onNodeWithText(text(R.string.sign_certificate_new_make)).assertIsNotEnabled()
        composeRule.onNodeWithText(text(R.string.sign_certificate_new_name)).performTextInput("Ioana \u0218tirbu")
        composeRule.onNodeWithText(text(R.string.sign_certificate_new_email)).performTextInput("ioana@example.com")
        composeRule.onNodeWithText(text(R.string.sign_certificate_new_make)).performClick()

        await(text(R.string.sign_certificate_made)).assertIsDisplayed()
        await(text(R.string.sign_certificates_about))
        await("Ioana \u0218tirbu").assertIsDisplayed()
        composeRule.onNodeWithText(text(R.string.sign_certificate_self), substring = true).assertIsDisplayed().performClick()
        await("ioana@example.com").assertIsDisplayed()
        scrolledTo(text(R.string.sign_certificate_self_about)).assertIsDisplayed()
        scrolledTo(text(R.string.sign_certificate_delete)).performClick()
        await(text(R.string.sign_certificate_delete_made)).assertIsDisplayed()
    }

    private companion object {
        /** Making a key of 3072 bits takes the emulators some seconds. */
        const val TIMEOUT_MS = 30_000L
    }
}
