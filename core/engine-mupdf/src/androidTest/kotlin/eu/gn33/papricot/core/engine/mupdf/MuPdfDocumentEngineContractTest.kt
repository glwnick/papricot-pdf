// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import eu.gn33.papricot.core.engine.api.DocumentEngine
import eu.gn33.papricot.core.engine.api.DocumentSource
import eu.gn33.papricot.core.testing.engine.ContentsDocument
import eu.gn33.papricot.core.testing.engine.DocumentEngineContract
import eu.gn33.papricot.core.testing.engine.PageLabelsDocument
import eu.gn33.papricot.core.testing.engine.PicturesDocument
import eu.gn33.papricot.core.testing.engine.PropertiesDocument
import eu.gn33.papricot.core.testing.engine.SearchDocument
import eu.gn33.papricot.core.testing.engine.SmokeDocument
import eu.gn33.papricot.core.testing.engine.TaggedDocument
import eu.gn33.papricot.core.testing.engine.TwoColumnsDocument
import eu.gn33.papricot.core.testing.engine.assetSource
import org.junit.runner.RunWith

/** The engine contract against MuPDF running in the test process. */
@RunWith(AndroidJUnit4::class)
class MuPdfDocumentEngineContractTest : DocumentEngineContract() {
    private val context = InstrumentationRegistry.getInstrumentation().context

    override fun createEngine(): DocumentEngine = MuPdfDocumentEngine()

    override fun smokeSource(): DocumentSource = context.assetSource(SmokeDocument.ASSET)

    override fun protectedSmokeSource(): DocumentSource = context.assetSource(SmokeDocument.PROTECTED_ASSET)

    override fun damagedSmokeSource(): DocumentSource = context.assetSource(SmokeDocument.DAMAGED_ASSET)

    override fun pageLabelsSource(): DocumentSource = context.assetSource(PageLabelsDocument.ASSET)

    override fun twoColumnsSource(): DocumentSource = context.assetSource(TwoColumnsDocument.ASSET)

    override fun contentsSource(): DocumentSource = context.assetSource(ContentsDocument.ASSET)

    override fun searchableSource(): DocumentSource = context.assetSource(SearchDocument.ASSET)

    override fun taggedSource(): DocumentSource = context.assetSource(TaggedDocument.ASSET)

    override fun picturesSource(): DocumentSource = context.assetSource(PicturesDocument.ASSET)

    override fun propertiesSource(): DocumentSource = context.assetSource(PropertiesDocument.ASSET)

    override fun protectedPropertiesSource(): DocumentSource = context.assetSource(PropertiesDocument.PROTECTED_ASSET)
}
