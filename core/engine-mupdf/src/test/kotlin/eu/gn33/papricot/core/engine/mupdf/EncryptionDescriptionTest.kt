// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.model.Encryption
import eu.gn33.papricot.core.model.EncryptionMethod
import org.junit.Test

/** MuPDF's description of a document's encryption, in each form `pdf_lookup_metadata` writes it. */
class EncryptionDescriptionTest {
    @Test
    fun aDocumentThatIsNotEncryptedHasNoEncryption() {
        assertThat(encryptionOf("None")).isNull()
        assertThat(encryptionOf(null)).isNull()
        assertThat(encryptionOf("")).isNull()
    }

    @Test
    fun oneMethodForEverything() {
        assertThat(encryptionOf("Standard V5 R6 256-bit AES")).isEqualTo(Encryption(EncryptionMethod.Aes, 256))
        assertThat(encryptionOf("Standard V2 R3 128-bit RC4")).isEqualTo(Encryption(EncryptionMethod.Rc4, 128))
        assertThat(encryptionOf("Standard V1 R2 40-bit RC4")).isEqualTo(Encryption(EncryptionMethod.Rc4, 40))
    }

    @Test
    fun theStreamsMethodCountsWhenStringsHaveAnother() {
        assertThat(encryptionOf("Standard V4 R4 128-bit streams: AES strings: RC4")).isEqualTo(Encryption(EncryptionMethod.Aes, 128))
        assertThat(encryptionOf("Standard V4 R4 128-bit streams: None strings: AES")).isEqualTo(Encryption(EncryptionMethod.Unknown, 128))
    }

    @Test
    fun aMethodMuPdfDoesNotNameIsUnknown() {
        assertThat(encryptionOf("Standard V4 R4 128-bit Unknown")).isEqualTo(Encryption(EncryptionMethod.Unknown, 128))
        // A description in another form (a later MuPDF) is not taken for no encryption.
        assertThat(encryptionOf("Something else")).isEqualTo(Encryption(EncryptionMethod.Unknown, keyBits = null))
    }
}
