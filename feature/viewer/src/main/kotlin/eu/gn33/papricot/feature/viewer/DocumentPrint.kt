// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import eu.gn33.papricot.core.engine.api.DocumentDamagedException
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.EngineDiedException
import eu.gn33.papricot.core.engine.api.PixelRegion
import eu.gn33.papricot.core.engine.api.RenderRequest
import eu.gn33.papricot.core.engine.api.RenderedPixels
import eu.gn33.papricot.core.model.DocumentInfo
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.PageSize
import eu.gn33.papricot.core.storage.ImagePdfWriter
import eu.gn33.papricot.core.storage.PdfImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.IOException
import java.io.OutputStream
import kotlin.math.max
import kotlin.math.min

/**
 * Prints a document (docs/adr/0028-print.md): writes the PDF the print dialog asks for, either the [original] file as it
 * is, when there is one to send, or the pages asked for, rendered by [session] and encoded by [encoder].
 * [name] is the print job's name.
 */
internal class DocumentPrint(
    val name: String,
    private val session: DocumentSession,
    original: OriginalFile?,
    private val encoder: StripEncoder,
    /** Whether the document still is its original file: not once it is edited (docs/adr/0036-saving.md). */
    private val isOriginal: () -> Boolean = { true },
) {
    private val original = original
        get() = field?.takeIf { isOriginal() }

    /** How many pages there are to print now. */
    val pageCount: Int get() = session.pageCount

    /** Whether the original file is sent, whatever the paper; rendered pages depend on it. */
    val sendsOriginal: Boolean get() = original != null

    /**
     * Writes the pages in [ranges] (zero-based, as the print framework gives them) to [out], for [paper] at [dpi] if the
     * print dialog says what they are, and returns the pages written: every page ([PrintPlan.ALL_PAGES]) for the
     * original file, which the print dialog cuts down itself. Throws [PrintFailure] if the document cannot be read, and
     * [IOException] if [out] cannot be written.
     */
    suspend fun write(ranges: List<IntRange>, paper: PrintPaper?, dpi: Int?, out: OutputStream): List<IntRange> {
        val file = original
        if (file != null) {
            copy(file, out)
            return listOf(PrintPlan.ALL_PAGES)
        }
        val pages = PrintPlan.pages(ranges, pageCount)
        val writer = ImagePdfWriter(out)
        for (page in pages) render(PageIndex(page), paper, dpi, writer)
        writer.finish()
        return PrintPlan.ranges(pages)
    }

    private suspend fun copy(original: OriginalFile, out: OutputStream) {
        val chunk = ByteArray(COPY_CHUNK_BYTES)
        var position = 0L
        while (true) {
            currentCoroutineContext().ensureActive()
            val count = try {
                original.read(position, chunk)
            } catch (e: IOException) {
                throw PrintFailure.Unreadable(e)
            }
            if (count < 0) break
            out.write(chunk, 0, count)
            position += count
        }
    }

    private suspend fun render(page: PageIndex, paper: PrintPaper?, dpi: Int?, writer: ImagePdfWriter) {
        val size = engineCall(page) { session.pageSize(page) }
        val zoom = PrintPlan.zoom(size, paper, dpi)
        val width = size.pixelWidth(zoom)
        val height = size.pixelHeight(zoom)
        writer.beginPage(size.width, size.height)
        for (strip in PrintPlan.strips(width, height)) {
            val request = RenderRequest(page, zoom, PixelRegion(0, strip.top, width, strip.height))
            val jpeg = engineCall(page) { session.render(request) }.use(encoder::encode)
            // The pixels cover the page exactly, so each strip's place in points follows from its rows.
            val top = strip.top * size.height / height
            writer.image(PdfImage(jpeg, width, strip.height), 0f, top, size.width, strip.height * size.height / height)
        }
        writer.endPage()
    }

    /**
     * Asks the engine for something on [page] with [block], turning its failures into [PrintFailure]s. Only the engine's
     * calls go through here, so a mistake of this app's own is not reported as a damaged or closed document.
     */
    private suspend fun <T> engineCall(page: PageIndex, block: suspend () -> T): T = try {
        block()
    } catch (e: CancellationException) {
        // An IllegalStateException too, but the print dialog cancelled the write: not a failure.
        throw e
    } catch (expected: DocumentDamagedException) {
        throw PrintFailure.PageDamaged(page.number)
    } catch (e: EngineDiedException) {
        throw PrintFailure.EngineStopped(e)
    } catch (e: IllegalStateException) {
        // The document was closed meanwhile.
        throw PrintFailure.Unreadable(e)
    }

    private companion object {
        const val COPY_CHUNK_BYTES = 64 * 1024
    }
}

/** The bytes of the file a document was opened from. */
internal fun interface OriginalFile {
    /** Reads into [buffer] from [position]: the number of bytes read, or -1 at the end. Throws [IOException] if it cannot. */
    fun read(position: Long, buffer: ByteArray): Int
}

/** Turns a strip of a rendered page into a JPEG image. */
internal fun interface StripEncoder {
    fun encode(pixels: RenderedPixels): ByteArray
}

/** Paper of [widthMils] by [heightMils] thousandths of an inch, as the print framework measures it. */
internal data class PrintPaper(val widthMils: Int, val heightMils: Int)

/** Why a document could not be printed; the print dialog shows it. */
internal sealed class PrintFailure(cause: Throwable? = null) : Exception(cause) {
    /** Page [number] (one-based) could not be rendered. */
    class PageDamaged(val number: Int) : PrintFailure()

    class EngineStopped(cause: Throwable) : PrintFailure(cause)

    /** The file could not be read, or the document was closed. */
    class Unreadable(cause: Throwable) : PrintFailure(cause)
}

/** The decisions of printing, apart from the engine and Android (docs/adr/0028-print.md). */
internal object PrintPlan {
    /** Every page, as Android's `PageRange.ALL_PAGES` says it. */
    val ALL_PAGES: IntRange = 0..Int.MAX_VALUE

    /** The resolution rendered pages have on paper at most, and when the printer does not say. */
    const val MAX_DPI: Int = 300

    /** Strips of a rendered page have at most this many pixels, besides the row they share with the next. */
    const val STRIP_PIXELS: Int = 4_000_000

    private const val POINTS_PER_INCH = 72f
    private const val MILS_PER_INCH = 1000f

    /**
     * Whether the original file can go to the printer as it is: a PDF (whose version the engine knows), not
     * encrypted, which needed no repair to open.
     */
    fun sendsOriginal(info: DocumentInfo): Boolean = info.version != null && info.security.encryption == null && !info.repaired

    /** The print job's name: the file's name, as a PDF's, since the print dialog may save it as one. */
    fun jobName(name: String): String = if (name.endsWith(".pdf", ignoreCase = true)) name else "$name.pdf"

    /** The pages in [ranges], in order, once each, of a document of [pageCount] pages. */
    fun pages(ranges: List<IntRange>, pageCount: Int): List<Int> =
        ranges.flatMap { range -> max(range.first, 0)..min(range.last, pageCount - 1) }.distinct().sorted()

    /** [pages], in order, as ranges of pages that follow one another. */
    fun ranges(pages: List<Int>): List<IntRange> {
        val ranges = mutableListOf<IntRange>()
        for (page in pages) {
            val last = ranges.lastOrNull()
            if (last != null && last.last + 1 == page) ranges[ranges.lastIndex] = last.first..page else ranges += page..page
        }
        return ranges
    }

    /**
     * Pixels per point to render a page of [size] at, so that it has [dpi] (at most [MAX_DPI]) on [paper] when fitted
     * to it as the print dialog lays it out, not turned (the paper is landscape if the reader chose so): a page larger
     * than the paper is printed smaller, and rendered so.
     */
    fun zoom(size: PageSize, paper: PrintPaper?, dpi: Int?): Float {
        val resolution = (dpi?.takeIf { it > 0 } ?: MAX_DPI).coerceAtMost(MAX_DPI) / POINTS_PER_INCH
        val fit = if (paper == null || paper.widthMils <= 0 || paper.heightMils <= 0) {
            1f
        } else {
            val paperWidth = paper.widthMils * POINTS_PER_INCH / MILS_PER_INCH
            val paperHeight = paper.heightMils * POINTS_PER_INCH / MILS_PER_INCH
            min(paperWidth / size.width, paperHeight / size.height)
        }
        return (fit * resolution).coerceAtMost(RenderRequest.MAX_ZOOM)
    }

    /**
     * The strips a page of [width] by [height] pixels renders in, top to bottom: each but the last also has the first
     * row of the next, which covers it, so no seam shows between them.
     */
    fun strips(width: Int, height: Int): List<Strip> {
        val rows = max(1, STRIP_PIXELS / width)
        return (0 until height step rows).map { top -> Strip(top, min(rows + 1, height - top)) }
    }

    /** Rows [top] to [top] + [height] of a rendered page. */
    data class Strip(val top: Int, val height: Int)
}
