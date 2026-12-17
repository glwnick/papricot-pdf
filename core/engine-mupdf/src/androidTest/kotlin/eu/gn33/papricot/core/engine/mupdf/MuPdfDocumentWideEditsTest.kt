// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import eu.gn33.papricot.core.engine.api.DocumentEngine
import eu.gn33.papricot.core.engine.api.DocumentSource
import eu.gn33.papricot.core.testing.engine.AnnotationsDocument
import eu.gn33.papricot.core.testing.engine.DocumentWideEditsContract
import eu.gn33.papricot.core.testing.engine.SmokeDocument
import eu.gn33.papricot.core.testing.engine.assetSource
import org.junit.runner.RunWith

/** The contract for flattening and outline entries against MuPDF running in the test process. */
@RunWith(AndroidJUnit4::class)
class MuPdfDocumentWideEditsTest : DocumentWideEditsContract() {
    private val context = InstrumentationRegistry.getInstrumentation().context

    override fun createEngine(): DocumentEngine = MuPdfDocumentEngine()

    override fun smokeSource(): DocumentSource = context.assetSource(SmokeDocument.ASSET)

    override fun annotationsSource(): DocumentSource = context.assetSource(AnnotationsDocument.ASSET)
}
