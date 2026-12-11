// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.ipc

import android.os.ParcelFileDescriptor
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import eu.gn33.papricot.core.engine.api.DocumentEngine
import eu.gn33.papricot.core.engine.api.DocumentSource
import eu.gn33.papricot.core.engine.api.FileDescriptorSource
import eu.gn33.papricot.core.testing.engine.ContentsDocument
import eu.gn33.papricot.core.testing.engine.DocumentEngineContract
import eu.gn33.papricot.core.testing.engine.PageLabelsDocument
import eu.gn33.papricot.core.testing.engine.PicturesDocument
import eu.gn33.papricot.core.testing.engine.PropertiesDocument
import eu.gn33.papricot.core.testing.engine.SearchDocument
import eu.gn33.papricot.core.testing.engine.SmokeDocument
import eu.gn33.papricot.core.testing.engine.TaggedDocument
import eu.gn33.papricot.core.testing.engine.TwoColumnsDocument
import eu.gn33.papricot.core.testing.engine.copyAssetToFile
import org.junit.After
import org.junit.runner.RunWith

/**
 * The engine contract against MuPDF in the isolated process, with documents passed as file descriptors, the way the
 * app passes files from the system picker. The contract's in-memory cases exercise the shared-memory path.
 */
@RunWith(AndroidJUnit4::class)
class RemoteDocumentEngineContractTest : DocumentEngineContract() {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val remote = RemoteDocumentEngine(instrumentation.targetContext)

    override fun createEngine(): DocumentEngine = remote

    override fun smokeSource(): DocumentSource = fileSource(SmokeDocument.ASSET)

    override fun protectedSmokeSource(): DocumentSource = fileSource(SmokeDocument.PROTECTED_ASSET)

    override fun damagedSmokeSource(): DocumentSource = fileSource(SmokeDocument.DAMAGED_ASSET)

    override fun pageLabelsSource(): DocumentSource = fileSource(PageLabelsDocument.ASSET)

    override fun twoColumnsSource(): DocumentSource = fileSource(TwoColumnsDocument.ASSET)

    override fun contentsSource(): DocumentSource = fileSource(ContentsDocument.ASSET)

    override fun searchableSource(): DocumentSource = fileSource(SearchDocument.ASSET)

    override fun taggedSource(): DocumentSource = fileSource(TaggedDocument.ASSET)

    override fun picturesSource(): DocumentSource = fileSource(PicturesDocument.ASSET)

    override fun propertiesSource(): DocumentSource = fileSource(PropertiesDocument.ASSET)

    override fun protectedPropertiesSource(): DocumentSource = fileSource(PropertiesDocument.PROTECTED_ASSET)

    @After
    fun unbind() = remote.close()

    private fun fileSource(asset: String): DocumentSource {
        val file = instrumentation.context.copyAssetToFile(asset, instrumentation.targetContext.cacheDir)
        val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        return FileDescriptorSource(file.name, descriptor.fileDescriptor, descriptor)
    }
}
