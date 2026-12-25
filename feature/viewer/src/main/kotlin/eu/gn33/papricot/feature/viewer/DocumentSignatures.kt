// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import eu.gn33.papricot.core.engine.api.DocumentDamagedException
import eu.gn33.papricot.core.engine.api.EngineDiedException
import eu.gn33.papricot.core.signing.CheckedSignature
import eu.gn33.papricot.core.signing.SignatureChecks
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import java.io.IOException
import java.security.cert.X509Certificate

/**
 * The signatures of the document the [changes] are made to, and what came of checking them (docs/adr/0062-signature-validation.md): checked
 * once [untilIdle] says the pages on screen are drawn, and again after each save, as they are about the file. Used
 * on the main thread, with [scope] running its coroutines there. [onEngineDied] runs if the engine does not survive it.
 */
@Stable
internal class DocumentSignatures(
    private val changes: DocumentChanges,
    private val scope: CoroutineScope,
    private val checks: SignatureChecks?,
    private val untilIdle: suspend () -> Unit,
    private val onEngineDied: () -> Unit,
) {
    /** Whether the document is signed, so there is something to say of it. */
    val hasAny: Boolean = checks != null && changes.session.info.signedCount > 0

    /** Each signature, in the order they were made; null until they are checked. */
    var checked: List<CheckedSignature>? by mutableStateOf(null)
        private set

    /** Whether the file could not be read again to check them. */
    var isUnreadable: Boolean by mutableStateOf(false)
        private set

    /** Whether the certificate last trusted could not be kept. */
    var isTrustLost: Boolean by mutableStateOf(false)
        private set

    /** Checks them now and after every save, for as long as the document is open. */
    fun start() {
        if (!hasAny) return
        val _ = scope.launch { snapshotFlow { changes.saves }.collectLatest { check() } }
    }

    /** Trusts [certificate] from now on, whichever document it signs. */
    fun trust(certificate: X509Certificate) {
        val _ = scope.launch {
            isTrustLost = try {
                checks?.trust(certificate)
                false
            } catch (expected: IOException) {
                true
            }
            if (!isTrustLost) check()
        }
    }

    /** The reader knows that the certificate was not kept. */
    fun forgetTrustLost() {
        isTrustLost = false
    }

    private suspend fun check() {
        untilIdle()
        try {
            checked = checks?.check(changes.session)
            isUnreadable = false
        } catch (expected: DocumentDamagedException) {
            isUnreadable = true
        } catch (expected: IOException) {
            isUnreadable = true
        } catch (expected: EngineDiedException) {
            onEngineDied()
        } catch (expected: IllegalStateException) {
            // Closed meanwhile, mostly, when there is nobody left to tell; if not, they cannot be checked either.
            isUnreadable = true
        }
    }
}
