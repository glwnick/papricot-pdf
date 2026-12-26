// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.storage

import android.content.Context
import android.net.Uri
import eu.gn33.papricot.core.model.PageSize
import java.io.File

/** Writes pictures as a PDF of their own, to be put into a document (docs/adr/0068-inserting-pages.md). */
fun interface PictureWriter {
    /**
     * Writes a page of [paper] for each of [pictures] into [target], as large on it as each can be. Called off the main
     * thread. Throws [UnreadablePictureException] for one that cannot be read, [java.io.IOException] if [target] cannot be
     * written, and [java.util.concurrent.CancellationException] once [isStopped].
     */
    fun write(pictures: List<Uri>, paper: PageSize, target: File, isStopped: () -> Boolean)

    /**
     * Whether what is at [uri] looks like a picture this device can read. Called off the main thread. Throws
     * [java.io.IOException] or [SecurityException] if it cannot be read at all.
     */
    fun isPicture(uri: Uri): Boolean = false
}

/** Writes the pictures providers give this app. */
class ContentPictureWriter(context: Context) : PictureWriter {
    private val resolver = context.applicationContext.contentResolver

    override fun write(pictures: List<Uri>, paper: PageSize, target: File, isStopped: () -> Boolean) =
        PicturePages.write(resolver, pictures, target, isStopped) { width, height -> PicturePage.fitted(width, height, paper) }

    override fun isPicture(uri: Uri): Boolean = PicturePages.isPicture(resolver, uri)
}
