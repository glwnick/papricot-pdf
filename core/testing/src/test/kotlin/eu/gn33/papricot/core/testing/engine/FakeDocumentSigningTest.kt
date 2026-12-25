// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.testing.engine

import eu.gn33.papricot.core.engine.api.DocumentSource
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.io.File

/** Runs the signing contract against the fake. */
class FakeDocumentSigningTest : DocumentSigningContract() {
    @get:Rule
    val folder = TemporaryFolder()

    private val fake = FakeDocumentEngine()

    override val writesPdfFiles = false

    override fun createEngine() = fake

    override fun source(asset: String): DocumentSource = when (asset) {
        FormsDocument.ASSET -> FormsDocument.fake
        FormsDocument.CERTIFIED_ASSET -> FormsDocument.fakeCertified
        SmokeDocument.ASSET -> SmokeDocument.fake
        SmokeDocument.PROTECTED_ASSET -> SmokeDocument.fakeProtected
        SmokeDocument.DAMAGED_ASSET -> SmokeDocument.fakeDamaged
        else -> error("No fake of $asset")
    }.asSource(asset.substringAfterLast('/'))

    override fun scratchDirectory(): File = folder.root

    override fun verifyAfterTest() = fake.assertNoLeaks()
}
