// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.ipc

import android.os.ParcelFileDescriptor
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import eu.gn33.papricot.core.engine.api.DocumentEngine
import eu.gn33.papricot.core.engine.api.DocumentSource
import eu.gn33.papricot.core.engine.api.FileDescriptorSource
import eu.gn33.papricot.core.testing.engine.ForeignPagesContract
import eu.gn33.papricot.core.testing.engine.PagesDocument
import eu.gn33.papricot.core.testing.engine.copyAssetToFile
import org.junit.After
import org.junit.runner.RunWith
import java.io.File

/** The contract for copying pages between documents against MuPDF in the isolated process. */
@RunWith(AndroidJUnit4::class)
class RemoteForeignPagesTest : ForeignPagesContract() {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val remote = RemoteDocumentEngine(instrumentation.targetContext)

    override fun createEngine(): DocumentEngine = remote

    override fun pagesSource(): DocumentSource {
        val file = instrumentation.context.copyAssetToFile(PagesDocument.ASSET, scratchDirectory())
        val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        return FileDescriptorSource(file.name, descriptor.fileDescriptor, descriptor)
    }

    override fun scratchDirectory(): File = instrumentation.targetContext.cacheDir

    @After
    fun unbind() = remote.close()
}
