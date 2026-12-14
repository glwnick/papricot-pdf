// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.ipc

import android.os.ParcelFileDescriptor
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import eu.gn33.papricot.core.engine.api.ByteArraySource
import eu.gn33.papricot.core.engine.api.DocumentEngine
import eu.gn33.papricot.core.engine.api.DocumentSource
import eu.gn33.papricot.core.engine.api.FileDescriptorSource
import eu.gn33.papricot.core.testing.engine.AnnotationsDocument
import eu.gn33.papricot.core.testing.engine.DocumentSavingContract
import eu.gn33.papricot.core.testing.engine.SmokeDocument
import eu.gn33.papricot.core.testing.engine.copyAssetToFile
import eu.gn33.papricot.core.testing.engine.leadingBytesOf
import org.junit.After
import org.junit.runner.RunWith
import java.io.File

/** The saving contract against MuPDF in the isolated process, which writes through the file descriptors it is given. */
@RunWith(AndroidJUnit4::class)
class RemoteDocumentSavingTest : DocumentSavingContract() {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val remote = RemoteDocumentEngine(instrumentation.targetContext)

    override fun createEngine(): DocumentEngine = remote

    override fun smokeSource(): DocumentSource = fileSource(SmokeDocument.ASSET)

    override fun protectedSmokeSource(): DocumentSource = fileSource(SmokeDocument.PROTECTED_ASSET)

    override fun damagedSmokeSource(): DocumentSource = fileSource(SmokeDocument.DAMAGED_ASSET)

    override fun annotationsSource(): DocumentSource = fileSource(AnnotationsDocument.ASSET)

    override fun leadingBytesSmokeSource(): DocumentSource =
        ByteArraySource(
            "smoke-leading.pdf",
            leadingBytesOf(instrumentation.context.assets.open(SmokeDocument.ASSET).use { it.readBytes() })
        )

    override fun scratchDirectory(): File = instrumentation.targetContext.cacheDir

    @After
    fun unbind() = remote.close()

    private fun fileSource(asset: String): DocumentSource {
        val file = instrumentation.context.copyAssetToFile(asset, instrumentation.targetContext.cacheDir)
        val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        return FileDescriptorSource(file.name, descriptor.fileDescriptor, descriptor)
    }
}
