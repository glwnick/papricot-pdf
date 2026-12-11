// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.testing.engine

import eu.gn33.papricot.core.model.DocumentMetadata
import eu.gn33.papricot.core.model.DocumentPermission
import eu.gn33.papricot.core.model.DocumentSecurity
import eu.gn33.papricot.core.model.Encryption
import eu.gn33.papricot.core.model.EncryptionMethod
import eu.gn33.papricot.core.model.PageSize
import eu.gn33.papricot.core.model.PdfVersion

/**
 * What `properties.pdf` contains (written by `tools/fixtures/make_properties.py`), so [DocumentEngineContract] can check
 * that an engine reads a document's properties, and the [FakeDocument] twin the fake engine opens.
 *
 * Three empty pages ([SIZES]), PDF [VERSION], every field of the information dictionary ([METADATA]: UTF-16 and
 * PDF's own encoding, right-to-left and non-Latin letters, long values, dates in two time zones), encrypted
 * with 128-bit AES and an owner password only: it opens without a password and denies all but [Accessibility]
 * ([SECURITY]).
 */
object PropertiesDocument {
    const val ASSET: String = "papricot-fixtures/properties.pdf"

    /** The same document with a user password as well, [PASSWORD]; it opens with either password. */
    const val PROTECTED_ASSET: String = "papricot-fixtures/properties-protected.pdf"

    const val PASSWORD: String = "papricot"

    /** Opens [PROTECTED_ASSET] as its owner, who may do everything. */
    const val OWNER_PASSWORD: String = "papricot-owner"

    val SIZES: List<PageSize> = listOf(PageSize(612f, 792f), PageSize(612f, 792f), PageSize(595f, 842f))

    val VERSION: PdfVersion = PdfVersion(1, 6)

    val METADATA: DocumentMetadata = DocumentMetadata(
        title = "Annual report 2026: field notes on reading, writing and keeping documents for a long time, with appendices",
        author = "Dana Levi (דנה לוי)",
        subject = "Übersicht über die Arbeit eines Jahres",
        keywords = "reports, archives, PDF, 文書, accessibility, long-term preservation, metadata",
        creator = "Papricot fixtures",
        producer = "make_properties.py",
        creationDate = "D:20260314093000+01'00'",
        modificationDate = "D:20261201174512Z",
    )

    val SECURITY: DocumentSecurity = DocumentSecurity(
        encryption = Encryption(EncryptionMethod.Aes, keyBits = 128),
        denied = DocumentPermission.entries.toSet() - DocumentPermission.Accessibility,
    )

    /** A [FakeDocument] with the same pages and properties as `properties.pdf`. */
    val fake: FakeDocument = FakeDocument(
        pages = SIZES.map { FakePage(size = it) },
        metadata = METADATA,
        version = VERSION,
        security = SECURITY,
    )

    /** A [FakeDocument] like `properties-protected.pdf`. */
    val fakeProtected: FakeDocument = fake.copy(password = PASSWORD, ownerPassword = OWNER_PASSWORD)
}
