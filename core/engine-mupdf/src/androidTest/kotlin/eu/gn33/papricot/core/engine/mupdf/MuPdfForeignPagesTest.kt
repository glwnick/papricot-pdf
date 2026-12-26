// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import eu.gn33.papricot.core.engine.api.DocumentEngine
import eu.gn33.papricot.core.engine.api.DocumentSource
import eu.gn33.papricot.core.testing.engine.ForeignPagesContract
import eu.gn33.papricot.core.testing.engine.PagesDocument
import eu.gn33.papricot.core.testing.engine.assetSource
import org.junit.runner.RunWith
import java.io.File

/** The contract for copying pages between documents against MuPDF running in the test process. */
@RunWith(AndroidJUnit4::class)
class MuPdfForeignPagesTest : ForeignPagesContract() {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    override fun createEngine(): DocumentEngine = MuPdfDocumentEngine()

    override fun pagesSource(): DocumentSource = instrumentation.context.assetSource(PagesDocument.ASSET)

    override fun scratchDirectory(): File = instrumentation.targetContext.cacheDir
}
