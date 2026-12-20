// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.testing.engine

import eu.gn33.papricot.core.engine.api.DocumentSource

/** Runs the forms contract against the fake. */
class FakeDocumentFormsTest : DocumentFormsContract() {
    private val fake = FakeDocumentEngine()

    override fun createEngine() = fake

    override fun smokeSource(): DocumentSource = SmokeDocument.fake.asSource("smoke.pdf")

    override fun formsSource(): DocumentSource = FormsDocument.fake.asSource("forms.pdf")

    override fun verifyAfterTest() = fake.assertNoLeaks()
}
