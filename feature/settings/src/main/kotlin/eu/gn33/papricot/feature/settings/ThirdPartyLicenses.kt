// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.settings

import android.content.res.AssetManager

/**
 * A component built into the app, from the licenses list the build writes into the assets (`licenses/index.tsv`, made
 * by `ThirdPartyLicensesTask` from `app/third-party.toml`; docs/adr/0030-settings-about-licenses.md).
 */
data class Component(
    val name: String,
    /** Empty when the list gives none. */
    val version: String,
    /** An SPDX license expression, such as "Apache-2.0". */
    val license: String,
    val website: String,
    /** A sentence the license asks to be shown, or empty. */
    val notice: String,
    /** Asset names of its license texts, in `licenses/`. */
    val texts: List<String>,
    /** The Maven libraries it covers, as `group:module:version`; empty for native code and files. */
    val libraries: List<String>,
)

/** The licenses screen's data, read from the assets. */
object ThirdPartyLicenses {
    private const val FOLDER = "licenses"
    private const val FIELDS = 7

    /** The app's own license text. */
    const val APP_LICENSE = "papricot.txt"

    fun components(assets: AssetManager): List<Component> = parse(assets.open("$FOLDER/index.tsv").use { it.reader().readText() })

    fun text(assets: AssetManager, name: String): String = assets.open("$FOLDER/$name").use { it.reader().readText() }

    fun parse(index: String): List<Component> = index.lines().filter { it.isNotEmpty() }.map { line ->
        val fields = line.split('\t')
        require(fields.size == FIELDS) { "Not a component: $line" }
        Component(
            name = fields[0],
            version = fields[1],
            license = fields[2],
            website = fields[3],
            notice = fields[4],
            texts = fields[5].split(',').filter { it.isNotEmpty() },
            libraries = fields[6].split(' ').filter { it.isNotEmpty() },
        )
    }
}

/** A part of a license text, as it is shown. */
sealed interface LicenseBlock {
    /** Prose, its lines joined, so it wraps to the screen. */
    data class Paragraph(val text: String) : LicenseBlock

    /** A title its writer underlined. */
    data class Heading(val text: String) : LicenseBlock

    /** Lines that line up in columns, kept as they are and shown in a fixed-width font. */
    data class Preformatted(val text: String) : LicenseBlock
}

/**
 * Turns a license text, written for 80 columns with a line break in every line, into blocks that wrap to the screen.
 * A paragraph ends at a blank line. Within one, a line break stays around a copyright line ("Copyright (c) 2014 ..."),
 * before a list item and after a short line (a heading, a name, an address line); a paragraph with columns (a long run of
 * spaces inside a line) stays as it is. Rules of dashes or equals signs go, and a short paragraph they underlined, or one
 * centered with spaces, is a heading.
 * A text written as a C comment loses its comment marks, a paragraph framed by lines of quote marks is shown in quotation
 * marks, and a list item marked with a letter "o" gets a bullet.
 */
object LicenseText {
    private val LIST_ITEM = Regex("""^(?:[-*•]|\(?[0-9]{1,2}[.)]|\(?[a-zA-Z][.)]|\([ivx]{1,4}\))\s""")
    private val COLUMNS = Regex("""\S {4,}\S""")
    private val RULE = Regex("""^[-=_*]{4,}$""")
    private val SPACES = Regex(" {2,}")
    private val COPYRIGHT = Regex("""^(?:(?:Copyright|COPYRIGHT)\s+(?:\([cC]\)|©|[0-9])|©\s*[0-9])""")
    private val LETTER_BULLET = Regex("""^o (?=\p{Lu})""")
    private val QUOTE_LINE = Regex("""^(?:"{2,3}|'{3})$""")

    /** A line this much shorter than the paragraph's longest ends where its writer wanted it to. */
    private const val SHORT_LINE = 0.6

    private val COMMENT_MARK = Regex("""^\s*(?:/\*+|\*+/|\*(?!\S))\s?""")

    /** A heading has at most this many lines. */
    private const val HEADING_LINES = 2

    /** A line indented this much, in a text written for 80 columns, is centered. */
    private const val CENTERED_INDENT = 8

    /** A centered line at most this long is a title. */
    private const val CENTERED_LENGTH = 60

    fun blocks(text: String): List<LicenseBlock> = paragraphs(uncommented(text)).mapNotNull { all ->
        val lines = all.filterNot { RULE.matches(it.trim()) }
        when {
            lines.isEmpty() -> null
            lines.size < all.size && lines.size <= HEADING_LINES -> LicenseBlock.Heading(lines.joinToString(" ") { it.trim() })
            lines.size <= HEADING_LINES && lines.all(::isCentered) -> LicenseBlock.Heading(lines.joinToString("\n") { it.trim() })
            lines.any { COLUMNS.containsMatchIn(it) } -> LicenseBlock.Preformatted(lines.joinToString("\n") { it.trimEnd() }.trimIndent())
            lines.size > 2 && QUOTE_LINE.matches(lines.first().trim()) && QUOTE_LINE.matches(lines.last().trim()) ->
                LicenseBlock.Paragraph("\u201C" + joined(lines.subList(1, lines.size - 1)) + "\u201D")
            else -> LicenseBlock.Paragraph(joined(lines))
        }
    }

    private fun isCentered(line: String): Boolean {
        val indent = line.indexOfFirst { it != ' ' }
        return indent >= CENTERED_INDENT && line.length - indent <= CENTERED_LENGTH
    }

    private fun uncommented(text: String): String =
        if (!text.trimStart().startsWith("/*")) text else text.lines().joinToString("\n") { it.replace(COMMENT_MARK, "") }

    private fun paragraphs(text: String): List<List<String>> {
        val result = mutableListOf<List<String>>()
        var current = mutableListOf<String>()
        for (line in text.replace("\r\n", "\n").replace('\u000C', '\n').lines()) {
            if (line.isBlank()) {
                if (current.isNotEmpty()) result += current
                current = mutableListOf()
            } else {
                current += line.replace('\t', ' ')
            }
        }
        if (current.isNotEmpty()) result += current
        return result
    }

    private fun joined(lines: List<String>): String {
        val longest = lines.maxOf { it.trim().length }
        return buildString {
            lines.forEachIndexed { index, line ->
                val words = line.trim().replace(SPACES, " ").replace(LETTER_BULLET, "\u2022 ")
                if (index > 0) {
                    val previous = lines[index - 1].trim()
                    val breaks = previous.length < longest * SHORT_LINE ||
                        COPYRIGHT.containsMatchIn(previous) ||
                        LIST_ITEM.containsMatchIn(words) ||
                        COPYRIGHT.containsMatchIn(words)
                    append(if (breaks) '\n' else ' ')
                }
                append(words)
            }
        }
    }
}
