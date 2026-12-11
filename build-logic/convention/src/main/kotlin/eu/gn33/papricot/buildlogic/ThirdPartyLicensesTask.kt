// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.buildlogic

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import java.io.File

/**
 * Checks that every library in a variant's runtime classpath has an entry in the third-party list
 * (`app/third-party.toml`), and writes the licenses screen's assets from it (docs/adr/0030-settings-about-licenses.md):
 * `licenses/index.tsv`, one component per line, and the license texts it names, plus the app's own license.
 *
 * Fails when a bundled library has no entry or more than one, when an entry is incomplete or names a text that does not
 * exist, and, with [failOnUnused], when an entry names a Maven group or module the variant does not bundle.
 */
@CacheableTask
abstract class ThirdPartyLicensesTask : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val components: RegularFileProperty

    /** The license texts the list names, and the app's own license; read through [repository]. */
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val texts: ConfigurableFileCollection

    /** The repository's root, which the list's paths are relative to. */
    @get:Internal
    abstract val repository: DirectoryProperty

    /** The variant's bundled libraries as `group:module:version`. */
    @get:Input
    abstract val libraries: ListProperty<String>

    @get:Input
    abstract val failOnUnused: Property<Boolean>

    @get:OutputDirectory
    abstract val output: DirectoryProperty

    @TaskAction
    fun generate() {
        val root = repository.get().asFile
        val entries = ThirdPartyList.parse(components.get().asFile.readText())
        val bundled = libraries.get().map { Library.of(it) }
        val problems = ThirdPartyList.problems(entries, bundled, failOnUnused.get()) +
            entries.flatMap { it.texts }.distinct().filterNot { File(root, it).isFile }.map { "Missing license text: $it" }
        if (problems.isNotEmpty()) {
            throw GradleException(
                "The third-party list (${components.get().asFile.name}) does not match what the app bundles:\n" +
                    problems.joinToString("\n") { "  - $it" } +
                    "\nSee docs/adr/0030-settings-about-licenses.md.",
            )
        }

        val folder = output.get().asFile.resolve("licenses")
        folder.deleteRecursively()
        folder.mkdirs()
        val index = entries
            .map { entry -> entry to bundled.filter { library -> entry.maven.any { library.matches(it) } } }
            .filter { (entry, libraries) -> entry.maven.isEmpty() || libraries.isNotEmpty() }
            .sortedBy { (entry, _) -> entry.name.lowercase() }
            .joinToString("") { (entry, libraries) ->
                listOf(
                    entry.name,
                    entry.version,
                    entry.license,
                    entry.website,
                    entry.notice,
                    entry.texts.joinToString(",") { textName(it) },
                    libraries.sortedBy { it.toString() }.joinToString(" "),
                ).joinToString("\t") + "\n"
            }
        folder.resolve("index.tsv").writeText(index)
        entries.flatMap { it.texts }.distinct().forEach { path -> File(root, path).copyTo(folder.resolve(textName(path))) }
        File(root, APP_LICENSE).copyTo(folder.resolve("papricot.txt"))
    }

    companion object {
        /** The app's own license, shown as "License" in About. */
        const val APP_LICENSE = "LICENSE"

        /** The asset name of the license text at [path]: unique, as paths are. */
        fun textName(path: String): String = path.replace('/', '_')
    }
}

/** A bundled library. */
data class Library(val group: String, val module: String, val version: String) {
    /** Whether a Maven entry, a group or a `group:module`, names this library. */
    fun matches(key: String): Boolean = key == group || key == "$group:$module"

    override fun toString() = "$group:$module:$version"

    companion object {
        fun of(coordinates: String): Library {
            val parts = coordinates.split(':')
            require(parts.size == COORDINATE_PARTS) { "Not group:module:version: $coordinates" }
            return Library(parts[0], parts[1], parts[2])
        }

        private const val COORDINATE_PARTS = 3
    }
}

/** One entry of the third-party list. */
data class ThirdPartyEntry(
    val name: String,
    val version: String,
    val license: String,
    val website: String,
    val notice: String,
    val texts: List<String>,
    val maven: List<String>,
    val native: List<String>,
    val files: List<String>,
)

/**
 * Reads the third-party list, which is TOML (`scripts/check-licenses.py` reads it with Python's own TOML reader), but
 * only as much of it as the list uses: `[[component]]` tables of strings and arrays of strings, with comments. Anything
 * else is an error rather than a guess.
 */
object ThirdPartyList {
    private val KEYS = setOf("name", "version", "license", "website", "notice", "texts", "maven", "native", "files", "prebuilt")
    private val LISTS = setOf("texts", "maven", "native", "files", "prebuilt")
    private const val ONE_STRING = """"((?:[^"\\]|\\["\\])*)""""
    private val STRING = Regex(ONE_STRING)
    private val STRINGS = Regex("""\s*(?:$ONE_STRING\s*(?:,\s*$ONE_STRING\s*)*,?\s*)?""")
    private val ESCAPE = Regex("""\\(["\\])""")

    fun parse(text: String): List<ThirdPartyEntry> {
        val tables = mutableListOf<MutableMap<String, Any>>()
        for ((number, line) in logicalLines(text)) {
            if (line == "[[component]]") {
                tables += mutableMapOf<String, Any>()
            } else {
                val table = tables.lastOrNull()
                expect(table != null) { "Line $number: a value outside a [[component]] table" }
                val key = line.substringBefore('=', "").trim()
                expect(key in KEYS) { "Line $number: unknown or missing key in \"$line\"" }
                expect(key !in table!!) { "Line $number: \"$key\" is given twice" }
                table[key] = value(key, line.substringAfter('=').trim(), number)
            }
        }
        return tables.mapIndexed { index, table -> entry(table, index + 1) }
    }

    /** The list's lines without comments or blanks, with their numbers; an array over several lines is one. */
    private fun logicalLines(text: String): List<Pair<Int, String>> {
        val result = mutableListOf<Pair<Int, String>>()
        var open: Pair<Int, String>? = null
        text.lines().forEachIndexed { index, raw ->
            val line = stripComment(raw).trim()
            val joined = open?.let { it.first to it.second + line } ?: (index + 1 to line)
            open = null
            when {
                joined.second.isEmpty() -> Unit
                joined.second.substringAfter('=').trim().let { it.startsWith("[") && !it.endsWith("]") } -> open = joined
                else -> result += joined
            }
        }
        expect(open == null) { "Line ${open?.first}: an array that does not end" }
        return result
    }

    /** A key's value: a list of strings for the keys in [LISTS], one string for the others. */
    private fun value(key: String, value: String, line: Int): Any {
        val isList = value.startsWith("[")
        expect(isList == key in LISTS) { "Line $line: \"$key\" has the wrong type" }
        if (isList) return strings(value.removePrefix("[").removeSuffix("]"), line)
        val single = strings(value, line).singleOrNull()
        expect(single != null) { "Line $line: not one string" }
        return single!!
    }

    /** What is wrong with [entries] for a variant that bundles [bundled]. */
    fun problems(entries: List<ThirdPartyEntry>, bundled: List<Library>, failOnUnused: Boolean): List<String> {
        val coverage = bundled.mapNotNull { library ->
            val covering = entries.filter { entry -> entry.maven.any { library.matches(it) } }
            when {
                covering.isEmpty() -> "No entry for the bundled library $library"
                covering.size > 1 -> "More than one entry for $library: ${covering.joinToString { it.name }}"
                else -> null
            }
        }
        val unused = if (!failOnUnused) {
            emptyList()
        } else {
            entries.flatMap { entry ->
                entry.maven.filter { key -> bundled.none { it.matches(key) } }
                    .map { "\"${entry.name}\" names $it, which the app does not bundle" }
            }
        }
        val names = entries.groupBy { it.name }.filterValues { it.size > 1 }.keys.map { "More than one entry is called \"$it\"" }
        return coverage + unused + names
    }

    private fun entry(table: Map<String, Any>, index: Int): ThirdPartyEntry {
        fun string(key: String, required: Boolean = false): String {
            val value = table[key] as String? ?: ""
            if (required && value.isBlank()) throw GradleException("Component $index has no $key")
            if (value.any { it == '\t' || it == '\n' }) throw GradleException("Component $index: $key has a tab or line break")
            return value
        }

        @Suppress("UNCHECKED_CAST")
        fun list(key: String) = table[key] as List<String>? ?: emptyList()
        val entry = ThirdPartyEntry(
            name = string("name", required = true),
            version = string("version"),
            license = string("license", required = true),
            website = string("website", required = true),
            notice = string("notice"),
            texts = list("texts"),
            maven = list("maven"),
            native = list("native"),
            files = list("files"),
        )
        if (entry.texts.isEmpty()) throw GradleException("\"${entry.name}\" names no license text")
        if (entry.maven.isEmpty() && entry.native.isEmpty() && entry.files.isEmpty()) {
            throw GradleException("\"${entry.name}\" names nothing it covers (maven, native or files)")
        }
        return entry
    }

    /** The double-quoted strings in [text], separated by commas; escapes beyond \" and \\ are not part of the list's TOML. */
    private fun strings(text: String, line: Int): List<String> {
        expect(STRINGS.matches(text)) { "Line $line: not strings separated by commas, or an unsupported escape, in \"$text\"" }
        return STRING.findAll(text).map { it.groupValues[1].replace(ESCAPE, "$1") }.toList()
    }

    private fun expect(condition: Boolean, problem: () -> String) {
        if (!condition) throw GradleException(problem())
    }

    /** [line] without a comment; a # inside a string stays. */
    private fun stripComment(line: String): String {
        var inString = false
        var escaped = false
        line.forEachIndexed { index, char ->
            when {
                escaped -> escaped = false
                char == '\\' && inString -> escaped = true
                char == '"' -> inString = !inString
                char == '#' && !inString -> return line.substring(0, index)
            }
        }
        return line
    }
}
