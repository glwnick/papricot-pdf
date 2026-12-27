// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.settings

import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.model.LineEnding
import eu.gn33.papricot.core.model.NoteIcon
import eu.gn33.papricot.core.model.PageFont
import eu.gn33.papricot.core.model.PageTextStyle
import eu.gn33.papricot.core.model.TextAlignment
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class SettingsRepositoryTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val file: File get() = File(folder.root, "settings.pb")

    private fun TestScope.repository() = SettingsRepository.create(file, backgroundScope)

    @Test
    fun startsWithTheDefaultsTheAppShipsWith() = runTest {
        assertThat(repository().settings.first()).isEqualTo(Settings())
    }

    @Test
    fun changesAreKeptInTheFile() = runTest {
        // The first store lives in its own scope, closed before the file is read again, as when the app restarts.
        val firstRun = CoroutineScope(coroutineContext + Job())
        SettingsRepository.create(file, firstRun).apply {
            setHistoryOff(true)
            setHideFromScreenshots(true)
            readingColors.change { READING }
            readingOptions.change { OPTIONS }
            setTheme(Theme.Dark)
            setWallpaperColors(false)
        }
        firstRun.coroutineContext[Job]!!.cancelAndJoin()

        val reread = SettingsRepository.create(file, backgroundScope).settings.first()
        assertThat(reread).isEqualTo(
            Settings(
                historyOff = true,
                hideFromScreenshots = true,
                readingColors = READING,
                readingOptions = OPTIONS,
                appearance = Appearance(Theme.Dark, wallpaperColors = false),
            ),
        )
    }

    @Test
    fun readingColorsAreAStoreOfTheirOwn() = runTest {
        val repository = repository()
        assertThat(repository.readingColors.colors.first()).isEqualTo(ReadingColors())
        repository.readingColors.change { ReadingColors(ReadingMode.Night) }
        assertThat(repository.readingColors.colors.first()).isEqualTo(ReadingColors(ReadingMode.Night))
        // Another mode keeps the custom colors for later.
        repository.readingColors.change { READING }
        repository.readingColors.change { it.copy(mode = ReadingMode.Sepia) }
        assertThat(repository.settings.first().readingColors).isEqualTo(READING.copy(mode = ReadingMode.Sepia))
    }

    @Test
    fun readingOptionsAreAStoreOfTheirOwn() = runTest {
        val repository = repository()
        assertThat(repository.readingOptions.options.first()).isEqualTo(ReadingOptions())
        repository.readingOptions.change { OPTIONS }
        assertThat(repository.readingOptions.options.first()).isEqualTo(OPTIONS)
        // A change starts from the options kept.
        repository.readingOptions.change { it.copy(keepScreenOn = false) }
        assertThat(repository.readingOptions.options.first()).isEqualTo(OPTIONS.copy(keepScreenOn = false))
        repository.readingOptions.change { OPTIONS }
        // The other settings are left as they were.
        assertThat(repository.settings.first()).isEqualTo(Settings(readingOptions = OPTIONS))
        for (lock in OrientationLock.entries) {
            repository.readingOptions.change { ReadingOptions(orientationLock = lock) }
            assertThat(repository.readingOptions.options.first().orientationLock).isEqualTo(lock)
        }
    }

    @Test
    fun formScriptsRunUnlessTurnedOff() = runTest {
        val repository = repository()
        assertThat(repository.formScripts.first()).isTrue()
        repository.setFormScripts(false)
        assertThat(repository.formScripts.first()).isFalse()
        assertThat(repository.settings.first()).isEqualTo(Settings(formScripts = false))
        repository.setFormScripts(true)
        assertThat(repository.settings.first()).isEqualTo(Settings())
    }

    @Test
    fun annotatingIsAStoreOfItsOwn() = runTest {
        val repository = repository()
        assertThat(repository.annotating.annotating.first()).isEqualTo(Annotating())
        repository.annotating.change { ANNOTATING }
        assertThat(repository.annotating.annotating.first()).isEqualTo(ANNOTATING)
        // A change starts from what is kept, and a tool's style can go back to the shipped one.
        repository.annotating.change { it.copy(styles = it.styles - AnnotatingTool.Pen) }
        assertThat(repository.settings.first().annotating.styleOf(AnnotatingTool.Pen)).isEqualTo(AnnotatingTool.Pen.shipped)
        // The other settings are left as they were.
        val withoutPen = ANNOTATING.copy(styles = ANNOTATING.styles - AnnotatingTool.Pen)
        assertThat(repository.settings.first()).isEqualTo(Settings(annotating = withoutPen))
    }

    @Test
    fun annotatingIsKeptInTheFile() = runTest {
        val firstRun = CoroutineScope(coroutineContext + Job())
        SettingsRepository.create(file, firstRun).annotating.change { ANNOTATING }
        firstRun.coroutineContext[Job]!!.cancelAndJoin()
        assertThat(SettingsRepository.create(file, backgroundScope).settings.first().annotating).isEqualTo(ANNOTATING)
    }

    @Test
    fun aToolStyleNoVersionWritesReadsAsTheShippedOneFieldByField() = runTest {
        // Field 14 (tool_styles) with the entry "pen" -> { color 0x00FF0000 (not opaque), width 3, opacity 0 }.
        val style = byteArrayOf(0x0D, 0x00, 0x00, 0xFF.toByte(), 0x00, 0x15, 0x00, 0x00, 0x40, 0x40)
        val entry = byteArrayOf(0x0A, 0x03, 'p'.code.toByte(), 'e'.code.toByte(), 'n'.code.toByte(), 0x12, style.size.toByte()) + style
        file.writeBytes(byteArrayOf(0x72, entry.size.toByte()) + entry)
        assertThat(repository().settings.first().annotating.styleOf(AnnotatingTool.Pen))
            .isEqualTo(AnnotatingTool.Pen.shipped.copy(width = 3f))
    }

    @Test
    fun aShapeStyleWithoutFillOrEndingsReadsAsTheShippedOne() = runTest {
        // Field 14 (tool_styles) with the entry "arrow" -> {}, as a version before shapes had them would have written.
        val key = "arrow".toByteArray()
        val entry = byteArrayOf(0x0A, key.size.toByte()) + key + byteArrayOf(0x12, 0x00)
        file.writeBytes(byteArrayOf(0x72, entry.size.toByte()) + entry)
        assertThat(repository().settings.first().annotating.styleOf(AnnotatingTool.Arrow)).isEqualTo(AnnotatingTool.Arrow.shipped)
    }

    @Test
    fun aShapeThisVersionDoesNotKnowIsARectangle() = runTest {
        // Field 16 (shape) "star".
        val name = "star".toByteArray()
        file.writeBytes(byteArrayOf(0x82.toByte(), 0x01, name.size.toByte()) + name)
        assertThat(repository().settings.first().annotating.shape).isEqualTo(AnnotatingTool.Rectangle)
    }

    @Test
    fun aTextBoxStyleWithoutAFontSizeOrWithAnUnknownOneReadsAsTheShippedOne() = runTest {
        // Field 14 (tool_styles) with the entry "callout" -> { font_size 13 }: field 8, a float, 13 = 0x41500000.
        val key = "callout".toByteArray()
        val style = byteArrayOf(0x45, 0x00, 0x00, 0x50, 0x41)
        val entry = byteArrayOf(0x0A, key.size.toByte()) + key + byteArrayOf(0x12, style.size.toByte()) + style
        file.writeBytes(byteArrayOf(0x72, entry.size.toByte()) + entry)
        assertThat(repository().settings.first().annotating.styleOf(AnnotatingTool.Callout)).isEqualTo(AnnotatingTool.Callout.shipped)
    }

    @Test
    fun aTextBoxToolThisVersionDoesNotKnowIsATextBox() = runTest {
        // Field 17 (text_box) "rectangle", a tool that does not write text.
        val name = "rectangle".toByteArray()
        file.writeBytes(byteArrayOf(0x8A.toByte(), 0x01, name.size.toByte()) + name)
        assertThat(repository().settings.first().annotating.textBox).isEqualTo(AnnotatingTool.TextBox)
    }

    @Test
    fun aToolThisVersionDoesNotKnowIsIgnored() = runTest {
        // Field 14 (tool_styles) with the entry "lasso" -> {}.
        val key = "lasso".toByteArray()
        val entry = byteArrayOf(0x0A, key.size.toByte()) + key + byteArrayOf(0x12, 0x00)
        file.writeBytes(byteArrayOf(0x72, entry.size.toByte()) + entry)
        assertThat(repository().settings.first().annotating).isEqualTo(Annotating())
    }

    @Test
    fun aTextMarkThatIsNotAMarkingToolReadsAsAHighlight() = runTest {
        val marks =
            listOf("pen" to AnnotatingTool.TextHighlight, "wavy" to AnnotatingTool.TextHighlight, "squiggly" to AnnotatingTool.Squiggly)
        for ((stored, read) in marks) {
            // Field 15 (text_mark), each in a file of its own: one store a file.
            val key = stored.toByteArray()
            val written = File(folder.root, "$stored.pb").apply { writeBytes(byteArrayOf(0x7A, key.size.toByte()) + key) }
            assertThat(SettingsRepository.create(written, backgroundScope).settings.first().annotating.textMark).isEqualTo(read)
        }
    }

    @Test
    fun anOrientationLockFromANewerVersionReadsAsNone() = runTest {
        // Field 8 (orientation_lock) with the value 9, which this version does not know, and field 6 on.
        file.writeBytes(byteArrayOf(0x40, 0x09, 0x30, 0x01))
        assertThat(repository().settings.first().readingOptions).isEqualTo(ReadingOptions(volumeKeysTurnPages = true))
    }

    @Test
    fun aReadingModeFromANewerVersionReadsAsTheOriginalColors() = runTest {
        // Field 3 (reading_mode) with the value 9, which this version does not know.
        file.writeBytes(byteArrayOf(0x18, 0x09))
        assertThat(repository().settings.first().readingColors).isEqualTo(ReadingColors())
    }

    @Test
    fun aThemeFromANewerVersionReadsAsTheSystemsAndKeepsTheOtherAppearance() = runTest {
        // Field 9 (theme) with the value 9, which this version does not know, and field 10 (wallpaper_colors_off) on.
        file.writeBytes(byteArrayOf(0x48, 0x09, 0x50, 0x01))
        assertThat(repository().settings.first().appearance).isEqualTo(Appearance(Theme.System, wallpaperColors = false))
    }

    @Test
    fun appearanceIsAFlowOfItsOwn() = runTest {
        val repository = repository()
        assertThat(repository.appearance.first()).isEqualTo(Appearance())
        repository.setTheme(Theme.Light)
        assertThat(repository.appearance.first()).isEqualTo(Appearance(Theme.Light))
    }

    @Test
    fun resetGoesBackToTheDefaults() = runTest {
        val repository = repository()
        repository.setHistoryOff(true)
        repository.readingColors.change { READING }
        repository.readingOptions.change { OPTIONS }
        repository.setTheme(Theme.Dark)
        repository.setWallpaperColors(false)
        repository.annotating.change { ANNOTATING }
        repository.reset()
        assertThat(repository.settings.first()).isEqualTo(Settings())
    }

    @Test
    fun aDamagedFileFallsBackToTheDefaults() = runTest {
        file.writeBytes(byteArrayOf(0x0A, 0x7F, 0x01))
        assertThat(repository().settings.first()).isEqualTo(Settings())
    }

    private companion object {
        val READING = ReadingColors(ReadingMode.Custom, CustomColors(0xFF12203A.toInt(), 0xFFFFC870.toInt()))
        val OPTIONS = ReadingOptions(volumeKeysTurnPages = true, keepScreenOn = true, orientationLock = OrientationLock.ReverseLandscape)
        val ANNOTATING = Annotating(
            stylusOnly = true,
            author = "Alex",
            styles = mapOf(
                AnnotatingTool.Pen to ToolStyle(0x000000, 1f, 0.75f),
                AnnotatingTool.Highlighter to ToolStyle(0x4CAF50, 24f, 0.25f),
                AnnotatingTool.Underline to ToolStyle(0x7B1FA2, 1f, 0.5f),
                AnnotatingTool.Rectangle to ToolStyle(0x1565C0, 4f, 0.5f, fill = 0xFFEB3B),
                AnnotatingTool.Arrow to ToolStyle(0x000000, 1f, 1f, lineStart = LineEnding.Circle, lineEnd = LineEnding.None),
                AnnotatingTool.Cloud to ToolStyle(0xD32F2F, 2f, 1f, fill = 0x000000),
                AnnotatingTool.Callout to ToolStyle(0x000000, 2f, 1f, fill = 0xFFEB3B, lineStart = LineEnding.Circle, fontSize = 18f),
                AnnotatingTool.Note to ToolStyle(0x4FC3F7, 1f, 1f, icon = NoteIcon.Key),
                AnnotatingTool.PageText to ToolStyle(
                    0x1565C0,
                    1f,
                    1f,
                    text = PageTextStyle(PageFont.Added("0a1b"), bold = true, italic = true, TextAlignment.End),
                ),
            ),
            textMark = AnnotatingTool.Underline,
            shape = AnnotatingTool.Cloud,
            textBox = AnnotatingTool.Callout,
            signatureDate = true,
        )
    }
}
