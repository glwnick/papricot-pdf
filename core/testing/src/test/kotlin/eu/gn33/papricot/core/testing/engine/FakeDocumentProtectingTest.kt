// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.testing.engine

import eu.gn33.papricot.core.engine.api.DocumentSource
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.io.File

/** Runs the protecting contract against the fake. */
class FakeDocumentProtectingTest : DocumentProtectingContract() {
    @get:Rule
    val folder = TemporaryFolder()

    private val fake = FakeDocumentEngine()

    override fun createEngine() = fake

    override fun smokeSource(): DocumentSource = SmokeDocument.fake.asSource("smoke.pdf")

    override fun protectedSmokeSource(): DocumentSource = SmokeDocument.fakeProtected.asSource("smoke-protected.pdf")

    override fun scratchDirectory(): File = folder.root

    override fun verifyAfterTest() = fake.assertNoLeaks()
}
