// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.ipc

import android.os.ParcelFileDescriptor
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import eu.gn33.papricot.core.engine.api.DocumentEngine
import eu.gn33.papricot.core.engine.api.DocumentSource
import eu.gn33.papricot.core.engine.api.FileDescriptorSource
import eu.gn33.papricot.core.testing.engine.CompressingDocument
import eu.gn33.papricot.core.testing.engine.DocumentCompressingContract
import eu.gn33.papricot.core.testing.engine.SmokeDocument
import eu.gn33.papricot.core.testing.engine.copyAssetToFile
import org.junit.After
import org.junit.runner.RunWith
import java.io.File

/** The compressing contract against MuPDF in the isolated process, which writes through the file descriptors it is given. */
@RunWith(AndroidJUnit4::class)
class RemoteDocumentCompressingTest : DocumentCompressingContract() {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val remote = RemoteDocumentEngine(instrumentation.targetContext)

    override fun createEngine(): DocumentEngine = remote

    override fun compressingSource(): DocumentSource = fileSource(CompressingDocument.ASSET)

    override fun protectedSmokeSource(): DocumentSource = fileSource(SmokeDocument.PROTECTED_ASSET)

    override fun scratchDirectory(): File = instrumentation.targetContext.cacheDir

    @After
    fun unbind() = remote.close()

    private fun fileSource(asset: String): DocumentSource {
        val file = instrumentation.context.copyAssetToFile(asset, instrumentation.targetContext.cacheDir)
        val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        return FileDescriptorSource(file.name, descriptor.fileDescriptor, descriptor)
    }
}
