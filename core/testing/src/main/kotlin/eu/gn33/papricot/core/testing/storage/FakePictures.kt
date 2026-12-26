// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.testing.storage

import android.graphics.Bitmap
import android.net.Uri
import eu.gn33.papricot.core.engine.api.FileDescriptorFile
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.storage.PicturePage
import eu.gn33.papricot.core.storage.PictureWriter
import eu.gn33.papricot.core.storage.UnreadablePictureException
import eu.gn33.papricot.core.testing.engine.FakeDocument
import eu.gn33.papricot.core.testing.engine.FakeDocumentEngine
import eu.gn33.papricot.core.testing.engine.FakePage
import eu.gn33.papricot.core.testing.engine.openOrFail
import kotlinx.coroutines.runBlocking
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.concurrent.CancellationException

/**
 * Pictures of [width] by [height] pixels wherever an address ends in "jpg"; those that do are there no more, or were damaged
 * since, if their address is one of [broken]. They become pages of a document [engine] can open.
 */
class FakePictures(private val engine: FakeDocumentEngine, private val width: Int, private val height: Int) : PictureWriter {
    val broken = mutableSetOf<String>()

    /** Called before each picture is written, with how many are. */
    var beforeWriting: (done: Int) -> Unit = {}

    override fun write(
        pictures: List<Uri>,
        target: File,
        goesOn: (done: Int) -> Boolean,
        pageFor: (width: Int, height: Int) -> PicturePage,
    ) = runBlocking {
        pictures.forEachIndexed { index, picture ->
            beforeWriting(index)
            if (!goesOn(index)) throw CancellationException("Stopped")
            if (picture.toString() in broken) throw UnreadablePictureException(index)
        }
        val pages = pictures.map { FakePage(size = pageFor(width, height).size) }
        engine.openOrFail(FakeDocument(pages).asSource()).use { session ->
            RandomAccessFile(target, "rw").use { file ->
                session.extractPages(pages.indices.map(::PageIndex), FileDescriptorFile(target.name, file.fd, file))
            }
        }
    }

    override fun isPicture(uri: Uri): Boolean {
        if (uri.toString() in broken) throw IOException("No $uri")
        return uri.toString().endsWith("jpg")
    }

    override fun thumbnail(uri: Uri, side: Int): Bitmap? =
        if (isPicture(uri)) Bitmap.createBitmap(side, side / 2, Bitmap.Config.ARGB_8888) else null
}
