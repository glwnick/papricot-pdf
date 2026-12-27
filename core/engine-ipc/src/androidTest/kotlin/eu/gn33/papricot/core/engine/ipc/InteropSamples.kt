// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.ipc

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.Stamp
import eu.gn33.papricot.core.model.AnnotationContent
import eu.gn33.papricot.core.model.AnnotationKind
import eu.gn33.papricot.core.model.BundledFont
import eu.gn33.papricot.core.model.LineEnding
import eu.gn33.papricot.core.model.LineSegment
import eu.gn33.papricot.core.model.NoteIcon
import eu.gn33.papricot.core.model.PageFont
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.PageTextStyle
import eu.gn33.papricot.core.model.Point
import eu.gn33.papricot.core.model.Quad
import eu.gn33.papricot.core.model.Rect
import eu.gn33.papricot.core.model.TextAlignment
import java.io.ByteArrayOutputStream
import kotlin.math.hypot

/**
 * One annotation of every kind the app writes, in each of its options, as the app's tools make them (docs/adr/0038 to
 * 0046), on page 1 of a blank Letter page: [InteropFilesTest] saves each in a file of its own.
 */
internal object InteropSamples {
    val PAGE = PageIndex(0)

    /** The edits of each sample, by the name of its file. */
    val all: Map<String, List<DocumentEdit>> by lazy {
        inks + marks + shapes + endings + textBoxes + notes + stamps + flattened + ("scripts" to scripts) +
            pageTexts.mapValues { listOf(DocumentEdit.AddAnnotation(PAGE, it.value)) }
    }

    /** A line in each script people write in most, for what the fonts of the app and of Android bring to a page. */
    val SCRIPTS = listOf(
        "Office affairs, fluently",
        "Καλημέρα κόσμε",
        "Добрый день",
        "שלום עולם",
        "السلام عليكم",
        "नमस्ते दुनिया",
        "日本語のテキスト",
        "中文文本",
        "한국어 텍스트",
    )

    /** Text written on the page in Edit mode, in each font of the app and way of writing: part of the page once saved. */
    val pageTexts: Map<String, AnnotationContent> by lazy {
        mapOf(
            "pagetext-sans" to pageText("Office affairs, fluently", PageTextStyle()),
            "pagetext-serif" to
                pageText("Office affairs, fluently", PageTextStyle(PageFont.Bundled(BundledFont.Serif), bold = true, italic = true)),
            "pagetext-mono" to pageText("Ten lines of code", PageTextStyle(PageFont.Bundled(BundledFont.Mono))),
            "pagetext-lines" to pageText("Two lines\nin the middle", PageTextStyle(alignment = TextAlignment.Center)),
            "pagetext-hebrew" to pageText("שלום עולם", PageTextStyle()),
            "pagetext-japanese" to pageText("日本語のテキスト", PageTextStyle()),
        )
    }

    private fun pageText(text: String, style: PageTextStyle) = AnnotationContent(
        AnnotationKind.PageText,
        Rect(100f, 200f, 500f, 230f),
        color = BLUE,
        text = text,
        fontSize = 2 * FONT_SIZE,
        textStyle = style,
    )

    /** They all are text of the page, as other programs read it out again. */
    private val scripts get() = SCRIPTS.mapIndexed { line, text ->
        add(textBox(text).copy(bounds = Rect(100f, 700f - line * 60f, 400f, 730f - line * 60f), borderWidth = 0f))
    } + DocumentEdit.FlattenAllAnnotations

    private val inks get() = mapOf(
        "ink-pen" to ink(BLUE, width = 2f, opacity = 1f),
        "ink-highlighter" to ink(YELLOW, width = 12f, opacity = 0.5f),
    ).mapValues { listOf(add(it.value)) }

    private val marks get() = mapOf(
        "mark-highlight" to AnnotationKind.Highlight to YELLOW,
        "mark-underline" to AnnotationKind.Underline to BLUE,
        "mark-strikeout" to AnnotationKind.StrikeOut to RED,
        "mark-squiggly" to AnnotationKind.Squiggly to GREEN,
        "mark-redact" to AnnotationKind.Redact to RED,
    ).entries.associate { (named, color) ->
        val (name, kind) = named
        name to listOf(add(AnnotationContent(kind, MARKED.bounds, color = color, quads = listOf(MARKED))))
    }

    private val shapes get() = mapOf(
        "shape-rectangle" to box(AnnotationKind.Square),
        "shape-rectangle-filled" to box(AnnotationKind.Square, fill = YELLOW),
        "shape-rectangle-translucent" to box(AnnotationKind.Square, fill = BLUE, opacity = 0.5f),
        "shape-rectangle-thick" to box(AnnotationKind.Square, width = 8f),
        "shape-ellipse" to box(AnnotationKind.Circle),
        "shape-ellipse-filled" to box(AnnotationKind.Circle, fill = GREEN),
        "shape-polygon" to corners(AnnotationKind.Polygon, POLYGON),
        "shape-polygon-filled" to corners(AnnotationKind.Polygon, POLYGON, fill = YELLOW),
        "shape-cloud" to corners(AnnotationKind.Polygon, POLYGON, cloudiness = 1f),
        "shape-polyline" to corners(AnnotationKind.PolyLine, POLYGON, end = LineEnding.ClosedArrow),
    ).mapValues { listOf(add(it.value)) }

    /** A line ending in each shape at both ends; an arrow, as the arrow tool draws it. */
    private val endings get() = LineEnding.entries.associate { ending ->
        "line-${ending.name.lowercase()}" to listOf(add(line(ending, ending)))
    } + ("line-arrow" to listOf(add(line(LineEnding.None, LineEnding.OpenArrow))))

    private val textBoxes get() = mapOf(
        "textbox-latin" to textBox("Interoperability, checked"),
        "textbox-filled" to textBox("A filled box", fill = YELLOW),
        "textbox-hebrew" to textBox("בדיקת תאימות"),
        "textbox-arabic" to textBox("اختبار التوافق"),
        "textbox-japanese" to textBox("互換性の確認"),
        "textbox-callout" to textBox("A callout", callout = Point(150f, 200f), ending = LineEnding.OpenArrow),
    ).mapValues { listOf(add(it.value)) }

    /** A note with each icon; replies are added by the test, which knows the note's id. */
    private val notes get() = NoteIcon.entries.associate { icon ->
        "note-${icon.name.lowercase()}" to listOf(add(note(icon)))
    }

    private val stamps get() = mapOf(
        "stamp-approved" to Stamp.Words("SBApproved", "APPROVED", "", STAMP_GREEN),
        "stamp-dated" to Stamp.Words("SBDraft", "DRAFT", "December 18, 2026", STAMP_BLUE),
        "stamp-dated-hebrew" to Stamp.Words("SBDraft", "טיוטה", "18 בדצמ׳ 2026", STAMP_BLUE),
        "stamp-picture-png" to Stamp.Picture(picture(Bitmap.CompressFormat.PNG)),
        "stamp-picture-jpeg" to Stamp.Picture(picture(Bitmap.CompressFormat.JPEG)),
        "signature" to Stamp.Signature(signature(), "Signature", color = STAMP_BLUE),
        "signature-dated" to Stamp.Signature(signature(), "Signature", "December 25, 2026", STAMP_BLUE),
    ).mapValues { listOf(DocumentEdit.AddStamp(PAGE, STAMP_BOX, it.value, AUTHOR)) }

    /** A signature flattened into the page, as a signer who wants it to stay put has it. */
    private val flattened get() = mapOf(
        "signature-flattened" to listOf(
            DocumentEdit.AddStamp(PAGE, STAMP_BOX, Stamp.Signature(signature(), "Signature", "December 25, 2026", STAMP_BLUE)),
            DocumentEdit.FlattenAllAnnotations,
        ),
    )

    fun add(content: AnnotationContent): DocumentEdit = DocumentEdit.AddAnnotation(PAGE, content.copy(author = AUTHOR))

    /** A note whose replies [InteropFilesTest] adds, as the note tool places it. */
    fun note(icon: NoteIcon = NoteIcon.Comment): AnnotationContent =
        AnnotationContent(AnnotationKind.Text, Rect(300f, 300f, 316f, 316f), color = NOTE_YELLOW, text = "A note", icon = icon)

    /** A zigzag stroke, its outline a ribbon [width] wide around its line, as the ink tools make one. */
    private fun ink(color: Int, width: Float, opacity: Float): AnnotationContent {
        val line = (0..ZIGZAG).map { i -> Point(150f + i * 40f, if (i % 2 == 0) 300f else 360f) }
        val half = width / 2
        val (left, right) = line.zipWithNext { a, b ->
            val length = hypot(b.x - a.x, b.y - a.y)
            val (nx, ny) = -(b.y - a.y) / length * half to (b.x - a.x) / length * half
            listOf(Point(a.x + nx, a.y + ny), Point(b.x + nx, b.y + ny)) to listOf(Point(a.x - nx, a.y - ny), Point(b.x - nx, b.y - ny))
        }.unzip().let { (l, r) -> l.flatten() to r.flatten() }
        val xs = line.map { it.x }
        val ys = line.map { it.y }
        return AnnotationContent(
            AnnotationKind.Ink,
            Rect(xs.min() - width, ys.min() - width, xs.max() + width, ys.max() + width),
            color = color,
            opacity = opacity,
            borderWidth = width,
            ink = listOf(line),
            outline = listOf(left + right.reversed()),
        )
    }

    private fun box(kind: AnnotationKind, fill: Int? = null, opacity: Float = 1f, width: Float = 2f) = AnnotationContent(
        kind,
        Rect(150f, 250f, 450f, 450f),
        color = RED,
        interiorColor = fill,
        opacity = opacity,
        borderWidth = width,
    )

    private fun corners(
        kind: AnnotationKind,
        points: List<Point>,
        fill: Int? = null,
        cloudiness: Float = 0f,
        end: LineEnding = LineEnding.None,
    ): AnnotationContent {
        val xs = points.map { it.x }
        val ys = points.map { it.y }
        return AnnotationContent(
            kind,
            Rect(xs.min() - MARGIN, ys.min() - MARGIN, xs.max() + MARGIN, ys.max() + MARGIN),
            color = RED,
            interiorColor = fill ?: if (kind == AnnotationKind.PolyLine) RED else null,
            borderWidth = 2f,
            vertices = points,
            cloudiness = cloudiness,
            lineEnd = end,
        )
    }

    private fun line(start: LineEnding, end: LineEnding): AnnotationContent {
        val segment = LineSegment(Point(150f, 400f), Point(450f, 300f))
        return AnnotationContent(
            AnnotationKind.Line,
            Rect(150f - MARGIN, 300f - MARGIN, 450f + MARGIN, 400f + MARGIN),
            color = RED,
            interiorColor = RED,
            borderWidth = 2f,
            line = segment,
            lineStart = start,
            lineEnd = end,
        )
    }

    private fun textBox(text: String, fill: Int? = null, callout: Point? = null, ending: LineEnding = LineEnding.None) =
        AnnotationContent(
            AnnotationKind.FreeText,
            Rect(200f, 300f, 450f, 330f),
            color = RED,
            interiorColor = fill,
            borderWidth = 1f,
            text = text,
            fontSize = FONT_SIZE,
            callout = callout,
            lineStart = ending,
        )

    /** A drawn signature as the vault keeps one: a pen's line on a clear ground, its edges smooth. */
    private fun signature(): ByteArray {
        val bitmap = Bitmap.createBitmap(SIGNATURE_WIDTH, SIGNATURE_HEIGHT, Bitmap.Config.ARGB_8888)
        try {
            val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = STAMP_BLUE or Color.BLACK
                style = Paint.Style.STROKE
                strokeWidth = PEN_WIDTH
                strokeCap = Paint.Cap.ROUND
            }
            val line = android.graphics.Path().apply {
                moveTo(PEN_WIDTH, SIGNATURE_HEIGHT * 0.7f)
                for (loop in 0 until LOOPS) {
                    val left = SIGNATURE_WIDTH * loop / LOOPS.toFloat()
                    val right = SIGNATURE_WIDTH * (loop + 1) / LOOPS.toFloat() - PEN_WIDTH
                    cubicTo(left, -SIGNATURE_HEIGHT * 0.4f, right, SIGNATURE_HEIGHT * 1.3f, right, SIGNATURE_HEIGHT * 0.5f)
                }
            }
            Canvas(bitmap).drawPath(line, pen)
            return ByteArrayOutputStream().use { out ->
                check(bitmap.compress(Bitmap.CompressFormat.PNG, JPEG_QUALITY, out)) { "The signature could not be encoded" }
                out.toByteArray()
            }
        } finally {
            bitmap.recycle()
        }
    }

    /** A picture as a reader may pick one: a red disc on a clear ground (PNG), or a photo's colors (JPEG). */
    private fun picture(format: Bitmap.CompressFormat): ByteArray {
        val bitmap = Bitmap.createBitmap(PICTURE_SIDE * 2, PICTURE_SIDE, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(bitmap)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG)
            if (format == Bitmap.CompressFormat.PNG) {
                paint.color = Color.RED
                canvas.drawCircle(PICTURE_SIDE.toFloat(), PICTURE_SIDE / 2f, PICTURE_SIDE / 2f, paint)
            } else {
                for ((index, color) in listOf(Color.BLUE, Color.GREEN, Color.YELLOW, Color.RED).withIndex()) {
                    paint.color = color
                    val left = index * PICTURE_SIDE / 2f
                    canvas.drawRect(left, 0f, left + PICTURE_SIDE / 2f, PICTURE_SIDE.toFloat(), paint)
                }
            }
            return ByteArrayOutputStream().use { out ->
                check(bitmap.compress(format, JPEG_QUALITY, out)) { "The picture could not be encoded" }
                out.toByteArray()
            }
        } finally {
            bitmap.recycle()
        }
    }

    private const val AUTHOR = "Dana Levi"
    private const val RED = 0xE53935
    private const val BLUE = 0x1565C0
    private const val GREEN = 0x43A047
    private const val YELLOW = 0xFFEB3B
    private const val NOTE_YELLOW = 0xFFD54F
    private const val STAMP_GREEN = 0x2E7D32
    private const val STAMP_BLUE = 0x1565C0
    private const val ZIGZAG = 7
    private const val MARGIN = 12f
    private const val FONT_SIZE = 14f
    private const val PICTURE_SIDE = 120
    private const val JPEG_QUALITY = 90
    private const val SIGNATURE_WIDTH = 1200
    private const val SIGNATURE_HEIGHT = 480
    private const val PEN_WIDTH = 24f
    private const val LOOPS = 4
    private val MARKED = Quad(Point(150f, 300f), Point(450f, 300f), Point(150f, 320f), Point(450f, 320f))
    private val POLYGON = listOf(Point(150f, 450f), Point(300f, 250f), Point(450f, 450f), Point(300f, 400f))
    private val STAMP_BOX = Rect(150f, 250f, 450f, 450f)
}
