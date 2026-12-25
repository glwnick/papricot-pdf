// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.signing

import java.security.GeneralSecurityException
import java.security.PrivateKey
import java.security.PublicKey
import java.security.Signature

/** Private keys and the public ones that go with them. */
internal object KeyPairs {
    /** Whether [key] is the private half of [public]: what it signs, the other verifies. */
    fun match(key: PrivateKey, public: PublicKey): Boolean {
        if (key.algorithm != public.algorithm) return false
        val algorithm = if (key.algorithm == "RSA") "SHA256withRSA" else "SHA256withECDSA"
        return try {
            val signed = Signature.getInstance(algorithm).run {
                initSign(key)
                update(PROBE)
                sign()
            }
            Signature.getInstance(algorithm).run {
                initVerify(public)
                update(PROBE)
                verify(signed)
            }
        } catch (@Suppress("SwallowedException") expected: GeneralSecurityException) {
            false
        }
    }

    private val PROBE = "papricot".encodeToByteArray()
}
