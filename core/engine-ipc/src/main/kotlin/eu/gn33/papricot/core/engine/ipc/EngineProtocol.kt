// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.ipc

import android.content.pm.ApplicationInfo
import eu.gn33.papricot.core.model.PageLabelStyle
import eu.gn33.papricot.core.model.Point
import eu.gn33.papricot.core.model.Quad

/** Constants shared by both sides of the engine binder protocol. */
internal object EngineProtocol {
    // OpenReply.status
    const val OPENED = 0
    const val PASSWORD_REQUIRED = 1
    const val INCORRECT_PASSWORD = 2
    const val UNREADABLE = 3
    const val READ_ERROR = 4

    // Error codes in session replies
    const val OK = 0
    const val ERROR_DAMAGED = 1
    const val ERROR_CANCELLED = 2
    const val ERROR_INTERNAL = 3

    /** In EditReply: there was nothing to undo or redo. */
    const val ERROR_NO_STEP = 4

    /** The app, asked for a signature, made none; only for sign. */
    const val ERROR_SIGNER = 5

    /** The file given to write into cannot be written; for extracting pages and for a new document. */
    const val ERROR_NOT_WRITTEN = 6

    /** Only the document's owner may do what was asked; only for protect. */
    const val ERROR_OWNER_ONLY = 7

    /** What reading a font came to (`FontReply.reading`). */
    const val FONT_USABLE = 0
    const val FONT_NONE = 1
    const val FONT_NOT_ALLOWED = 2
    const val FONT_READ_ERROR = 3

    // IEngineSession.edit actions
    const val EDIT_ADD = 0
    const val EDIT_CHANGE = 1
    const val EDIT_DELETE = 2
    const val EDIT_MOVE = 3
    const val EDIT_RESTYLE = 4
    const val EDIT_ERASE = 5
    const val EDIT_FLATTEN = 6
    const val EDIT_FLATTEN_ALL = 7
    const val EDIT_OUTLINE = 8
    const val EDIT_FILL = 9
    const val EDIT_TOGGLE = 10
    const val EDIT_CHOOSE = 11
    const val EDIT_RESET_FORM = 12
    const val EDIT_FLATTEN_FORM = 13
    const val EDIT_MOVE_PAGES = 14
    const val EDIT_ROTATE_PAGES = 15
    const val EDIT_DELETE_PAGES = 16
    const val EDIT_DUPLICATE_PAGES = 17
    const val EDIT_BLANK_PAGE = 18
    const val EDIT_DETAILS = 19
    const val EDIT_HIDDEN_DATA = 20
    const val EDIT_REDACT = 21
    const val EDIT_MARK = 22

    /** How many counts pendingRedactions gives. */
    const val REDACTION_COUNTS = 3

    /** Page label styles in PageLabelsReply: the names the PDF format uses, as characters. */
    private val LABEL_STYLES = mapOf(
        PageLabelStyle.None to 0,
        PageLabelStyle.Decimal to 'D'.code,
        PageLabelStyle.UpperRoman to 'R'.code,
        PageLabelStyle.LowerRoman to 'r'.code,
        PageLabelStyle.UpperLetters to 'A'.code,
        PageLabelStyle.LowerLetters to 'a'.code,
    )
    private val LABEL_STYLES_BY_CODE = LABEL_STYLES.entries.associate { (style, code) -> code to style }

    fun encodeLabelStyle(style: PageLabelStyle): Int = LABEL_STYLES.getValue(style)

    /** An unknown code labels with the prefix alone, as the engine does for a style it does not know. */
    fun decodeLabelStyle(code: Int): PageLabelStyle = LABEL_STYLES_BY_CODE[code] ?: PageLabelStyle.None

    const val MUPDF_LIBRARY = "libmupdf_java.so"

    /** A quad travels as 8 floats: x and y of the upper-left, upper-right, lower-left and lower-right corners. */
    private const val FLOATS_PER_POINT = 2
    private const val POINTS_PER_QUAD = 4
    const val FLOATS_PER_QUAD = FLOATS_PER_POINT * POINTS_PER_QUAD

    fun encodeQuads(quads: List<Quad>): FloatArray =
        quads.flatMap { listOf(it.upperLeft, it.upperRight, it.lowerLeft, it.lowerRight) }.flatMap { listOf(it.x, it.y) }.toFloatArray()

    fun decodeQuads(floats: FloatArray): List<Quad> = floats.toList()
        .chunked(FLOATS_PER_POINT) { (x, y) -> Point(x, y) }
        .chunked(POINTS_PER_QUAD) { corners -> Quad(corners[UPPER_LEFT], corners[UPPER_RIGHT], corners[LOWER_LEFT], corners[LOWER_RIGHT]) }

    private const val UPPER_LEFT = 0
    private const val UPPER_RIGHT = 1
    private const val LOWER_LEFT = 2
    private const val LOWER_RIGHT = 3

    /** The APK files of the app, where native libraries are stored. */
    fun apkPaths(info: ApplicationInfo): List<String> = listOf(info.sourceDir) + info.splitSourceDirs.orEmpty()
}
