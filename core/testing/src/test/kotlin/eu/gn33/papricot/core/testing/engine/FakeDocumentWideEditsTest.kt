// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.testing.engine

import eu.gn33.papricot.core.engine.api.DocumentSource

/** Runs the contract for flattening and outline entries against the fake. */
class FakeDocumentWideEditsTest : DocumentWideEditsContract() {
    private val fake = FakeDocumentEngine()

    override fun createEngine() = fake

    override fun smokeSource(): DocumentSource = SmokeDocument.fake.asSource("smoke.pdf")

    override fun annotationsSource(): DocumentSource = AnnotationsDocument.fake.asSource("annotations.pdf")

    override fun verifyAfterTest() = fake.assertNoLeaks()
}
