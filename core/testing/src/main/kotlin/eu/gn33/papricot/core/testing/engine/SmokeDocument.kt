// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.testing.engine

import eu.gn33.papricot.core.model.DocumentSecurity
import eu.gn33.papricot.core.model.Encryption
import eu.gn33.papricot.core.model.EncryptionMethod
import eu.gn33.papricot.core.model.PdfVersion
import eu.gn33.papricot.core.model.Rect

/**
 * What `smoke.pdf` contains, so [DocumentEngineContract] can check any engine against it, and the [FakeDocument] twin
 * that the fake engine opens.
 * The files are assets of this module ([ASSET], [PROTECTED_ASSET], [DAMAGED_ASSET]), so they are in every test APK that depends on it.
 * `smoke-protected.pdf` was made with `qpdf --encrypt --user-password=papricot --owner-password=papricot-owner --bits=256`,
 * and `smoke-damaged.pdf` with `tools/fixtures/make_damaged.py`.
 *
 * Page 1 (A4): the text "Papricot smoke test" with its baseline at y 82, above a green box.
 * Page 2 (A4): the text "Page two".
 * The protected copy has the same pages and opens with [PASSWORD]; so has the damaged one, once repaired.
 */
object SmokeDocument {
    const val ASSET: String = "papricot-fixtures/smoke.pdf"
    const val PROTECTED_ASSET: String = "papricot-fixtures/smoke-protected.pdf"
    const val DAMAGED_ASSET: String = "papricot-fixtures/smoke-damaged.pdf"

    const val PAGE_COUNT: Int = 2
    const val PAGE_WIDTH: Float = 595f
    const val PAGE_HEIGHT: Float = 842f

    const val PAGE_1_TEXT: String = "Papricot smoke test"
    const val PAGE_2_TEXT: String = "Page two"

    /** User password of the protected copy. */
    const val PASSWORD: String = "papricot"

    /** The PDF version both copies declare. */
    val VERSION: PdfVersion = PdfVersion(1, 7)

    /** How the protected copy is encrypted; it denies nothing. */
    val PROTECTED_SECURITY: DocumentSecurity = DocumentSecurity(Encryption(EncryptionMethod.Aes, keyBits = 256))

    /** The green box on page 1. */
    val GREEN_BOX: Rect = Rect(72f, 142f, 523f, 342f)

    /** Opaque ARGB color of [GREEN_BOX]: PDF color 0.18 0.42 0.25. */
    const val GREEN: Int = 0xFF2E6B40.toInt()

    /** Generous area that contains the first line of text on each page, for checking search hit positions. */
    val FIRST_LINE_AREA: Rect = Rect(60f, 40f, 420f, 100f)

    /** A [FakeDocument] with the same content as `smoke.pdf`. */
    val fake: FakeDocument = FakeDocument(
        pages = listOf(
            FakePage(
                boxes = listOf(FakeBox(GREEN_BOX, GREEN)),
                text = listOf(FakeTextRun(PAGE_1_TEXT, Rect(72f, 58f, 330f, 90f))),
            ),
            FakePage(text = listOf(FakeTextRun(PAGE_2_TEXT, Rect(72f, 58f, 190f, 90f)))),
        ),
    )

    /** A [FakeDocument] with the same content as `smoke-protected.pdf`. */
    val fakeProtected: FakeDocument = fake.copy(password = PASSWORD, security = PROTECTED_SECURITY)

    /** A [FakeDocument] with the same content as `smoke-damaged.pdf`. */
    val fakeDamaged: FakeDocument = fake.copy(repaired = true)
}
