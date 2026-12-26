// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.storage

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import java.io.File

/**
 * Writes pictures as a PDF of their own, to be put into a document (docs/adr/0068-inserting-pages.md) or kept as one
 * (docs/adr/0071-pictures-to-pdf.md). Everything here is called off the main thread.
 */
interface PictureWriter {
    /**
     * Writes a page for each of [pictures] into [target]; [pageFor] says what the page of one of so many pixels across and
     * down is like. [goesOn] is told how many are written before each, and stops it by returning false. Throws
     * [UnreadablePictureException] for one that cannot be read, [java.io.IOException] if [target] cannot be written, and
     * [java.util.concurrent.CancellationException] once stopped.
     */
    fun write(pictures: List<Uri>, target: File, goesOn: (done: Int) -> Boolean, pageFor: (width: Int, height: Int) -> PicturePage)

    /**
     * Whether what is at [uri] looks like a picture this device can read. Throws [java.io.IOException] or
     * [SecurityException] if it cannot be read at all.
     */
    fun isPicture(uri: Uri): Boolean

    /** The picture at [uri], at most [side] pixels across and down, to recognize it by; null if it cannot be read. */
    fun thumbnail(uri: Uri, side: Int): Bitmap?

    /** Can read no picture. */
    object None : PictureWriter {
        override fun write(
            pictures: List<Uri>,
            target: File,
            goesOn: (done: Int) -> Boolean,
            pageFor: (width: Int, height: Int) -> PicturePage,
        ) = throw UnreadablePictureException(0)

        override fun isPicture(uri: Uri): Boolean = false

        override fun thumbnail(uri: Uri, side: Int): Bitmap? = null
    }
}

/** Writes the pictures providers give this app. */
class ContentPictureWriter(context: Context) : PictureWriter {
    private val resolver = context.applicationContext.contentResolver

    override fun write(
        pictures: List<Uri>,
        target: File,
        goesOn: (done: Int) -> Boolean,
        pageFor: (width: Int, height: Int) -> PicturePage,
    ) = PicturePages.write(resolver, pictures, target, goesOn, pageFor)

    override fun isPicture(uri: Uri): Boolean = PicturePages.isPicture(resolver, uri)

    override fun thumbnail(uri: Uri, side: Int): Bitmap? = PicturePages.thumbnail(resolver, uri, side)
}
