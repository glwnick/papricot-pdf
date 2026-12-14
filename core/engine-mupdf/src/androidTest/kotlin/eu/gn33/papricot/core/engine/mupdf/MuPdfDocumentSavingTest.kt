// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import eu.gn33.papricot.core.engine.api.ByteArraySource
import eu.gn33.papricot.core.engine.api.DocumentEngine
import eu.gn33.papricot.core.engine.api.DocumentSource
import eu.gn33.papricot.core.testing.engine.AnnotationsDocument
import eu.gn33.papricot.core.testing.engine.DocumentSavingContract
import eu.gn33.papricot.core.testing.engine.SmokeDocument
import eu.gn33.papricot.core.testing.engine.assetSource
import eu.gn33.papricot.core.testing.engine.leadingBytesOf
import org.junit.runner.RunWith
import java.io.File

/** The saving contract against MuPDF running in the test process. */
@RunWith(AndroidJUnit4::class)
class MuPdfDocumentSavingTest : DocumentSavingContract() {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.context

    override fun createEngine(): DocumentEngine = MuPdfDocumentEngine()

    override fun smokeSource(): DocumentSource = context.assetSource(SmokeDocument.ASSET)

    override fun protectedSmokeSource(): DocumentSource = context.assetSource(SmokeDocument.PROTECTED_ASSET)

    override fun damagedSmokeSource(): DocumentSource = context.assetSource(SmokeDocument.DAMAGED_ASSET)

    override fun annotationsSource(): DocumentSource = context.assetSource(AnnotationsDocument.ASSET)

    override fun leadingBytesSmokeSource(): DocumentSource =
        ByteArraySource("smoke-leading.pdf", leadingBytesOf(context.assets.open(SmokeDocument.ASSET).use { it.readBytes() }))

    override fun scratchDirectory(): File = instrumentation.targetContext.cacheDir
}
