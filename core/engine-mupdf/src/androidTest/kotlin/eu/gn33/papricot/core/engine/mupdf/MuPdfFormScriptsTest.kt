// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import eu.gn33.papricot.core.engine.api.DocumentEngine
import eu.gn33.papricot.core.engine.api.DocumentSource
import eu.gn33.papricot.core.testing.engine.FormScriptsContract
import eu.gn33.papricot.core.testing.engine.ScriptsDocument
import eu.gn33.papricot.core.testing.engine.assetSource
import org.junit.runner.RunWith

/** The form scripts contract against MuPDF running in the test process. */
@RunWith(AndroidJUnit4::class)
class MuPdfFormScriptsTest : FormScriptsContract() {
    override fun createEngine(): DocumentEngine = MuPdfDocumentEngine()

    override fun scriptsSource(): DocumentSource =
        InstrumentationRegistry.getInstrumentation().context.assetSource(ScriptsDocument.ASSET)
}
