// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.testing.engine

import eu.gn33.papricot.core.engine.api.DocumentSource
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.io.File

/** Runs the saving contract against the fake. */
class FakeDocumentSavingTest : DocumentSavingContract() {
    @get:Rule
    val folder = TemporaryFolder()

    private val fake = FakeDocumentEngine()

    override fun createEngine() = fake

    override fun smokeSource(): DocumentSource = SmokeDocument.fake.asSource("smoke.pdf")

    override fun protectedSmokeSource(): DocumentSource = SmokeDocument.fakeProtected.asSource("smoke-protected.pdf")

    override fun damagedSmokeSource(): DocumentSource = SmokeDocument.fakeDamaged.asSource("smoke-damaged.pdf")

    override fun annotationsSource(): DocumentSource = AnnotationsDocument.fake.asSource("annotations.pdf")

    override fun leadingBytesSmokeSource(): DocumentSource = SmokeDocument.fake.copy(bytesBeforeHeader = true).asSource("smoke-leading.pdf")

    override fun scratchDirectory(): File = folder.root

    override fun verifyAfterTest() = fake.assertNoLeaks()
}
