// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.settings

import android.content.Context
import androidx.datastore.core.CorruptionException
import androidx.datastore.core.DataStore
import androidx.datastore.core.DataStoreFactory
import androidx.datastore.core.Serializer
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import com.google.protobuf.InvalidProtocolBufferException
import eu.gn33.papricot.core.model.LineEnding
import eu.gn33.papricot.core.model.NoteIcon
import eu.gn33.papricot.core.model.PageFont
import eu.gn33.papricot.core.model.PageTextStyle
import eu.gn33.papricot.core.model.TextAlignment
import eu.gn33.papricot.core.settings.proto.StoredSettings
import eu.gn33.papricot.core.settings.proto.StoredSettingsOrBuilder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import eu.gn33.papricot.core.settings.proto.OrientationLock as StoredOrientationLock
import eu.gn33.papricot.core.settings.proto.ReadingMode as StoredReadingMode
import eu.gn33.papricot.core.settings.proto.Theme as StoredTheme
import eu.gn33.papricot.core.settings.proto.ToolStyle as StoredToolStyle

/** The user's settings. Every default is the setting the app ships with. */
data class Settings(
    /** Recents and remembered positions are not kept. */
    val historyOff: Boolean = false,
    /** Document content is hidden from screenshots and the recents screen. */
    val hideFromScreenshots: Boolean = false,
    /** Nothing is added to the history; what it holds stays. */
    val incognito: Boolean = false,
    /** How pages are colored for reading. */
    val readingColors: ReadingColors = ReadingColors(),
    /** Volume keys, the screen staying on and its orientation while reading. */
    val readingOptions: ReadingOptions = ReadingOptions(),
    /** How the app itself looks. */
    val appearance: Appearance = Appearance(),
    /** A stylus only or fingers too, the author name and how the tools draw, in annotate mode. */
    val annotating: Annotating = Annotating(),
    /** The scripts of forms run while they are filled in, for their checks and calculations (docs/adr/0053-form-scripts.md). */
    val formScripts: Boolean = true,
)

/**
 * Reads and changes the settings, stored with Proto DataStore in app-private storage. One instance per process
 * (DataStore allows only one per file); the app creates it once, with [create].
 */
class SettingsRepository(private val store: DataStore<StoredSettings>) {
    val settings: Flow<Settings> = store.data.map { it.toSettings() }

    suspend fun setHistoryOff(off: Boolean) = edit { setHistoryOff(off) }

    suspend fun setHideFromScreenshots(hide: Boolean) = edit { setHideFromScreenshots(hide) }

    suspend fun setIncognito(on: Boolean) = edit { setIncognito(on) }

    /** Incognito and screenshots, for the activity's windows and the parts of the app that show incognito. */
    val privacy: Flow<Privacy> = settings.map { Privacy(it.incognito, it.hideFromScreenshots) }.distinctUntilChanged()

    /** How the app itself looks, without the other settings, so a change elsewhere does not draw the app again. */
    val appearance: Flow<Appearance> = settings.map { it.appearance }.distinctUntilChanged()

    suspend fun setTheme(theme: Theme) = edit { setTheme(theme.stored) }

    suspend fun setWallpaperColors(on: Boolean) = edit { setWallpaperColorsOff(!on) }

    /** The reading colors as a store of their own, for the viewer. */
    val readingColors: ReadingColorsStore = object : ReadingColorsStore {
        override val colors: Flow<ReadingColors> = settings.map { it.readingColors }.distinctUntilChanged()

        override suspend fun change(change: (ReadingColors) -> ReadingColors) = edit {
            val colors = change(ReadingColors(readingMode.toMode(), customColors()))
            setReadingMode(colors.mode.stored)
            setCustomPaper(colors.custom?.paper ?: 0)
            setCustomInk(colors.custom?.ink ?: 0)
        }
    }

    /** The reading options as a store of their own, for the viewer. */
    val readingOptions: ReadingOptionsStore = object : ReadingOptionsStore {
        override val options: Flow<ReadingOptions> = settings.map { it.readingOptions }.distinctUntilChanged()

        override suspend fun change(change: (ReadingOptions) -> ReadingOptions) = edit {
            val options = change(ReadingOptions(volumeKeysTurnPages, keepScreenOn, orientationLock.toLock()))
            setVolumeKeysTurnPages(options.volumeKeysTurnPages)
            setKeepScreenOn(options.keepScreenOn)
            setOrientationLock(options.orientationLock.stored)
        }
    }

    /** Annotating as a store of its own, for the viewer and the settings screen. */
    val annotating: AnnotatingStore = object : AnnotatingStore {
        override val annotating: Flow<Annotating> = settings.map { it.annotating }.distinctUntilChanged()

        override suspend fun change(change: (Annotating) -> Annotating) = edit {
            val annotating = change(toAnnotating())
            setStylusOnly(annotating.stylusOnly)
            setAuthorName(annotating.author)
            setTextMark(annotating.textMark.key)
            setShape(annotating.shape.key)
            setTextBox(annotating.textBox.key)
            setErasePartly(annotating.erasePartly)
            setStamp(annotating.stamp)
            setStampDate(annotating.stampDate)
            setSignatureDate(annotating.signatureDate)
            clearToolStyles()
            for ((tool, style) in annotating.styles) putToolStyles(tool.key, style.stored)
        }
    }

    /** Whether the scripts of forms run, for the viewer. */
    val formScripts: Flow<Boolean> = settings.map { it.formScripts }.distinctUntilChanged()

    suspend fun setFormScripts(on: Boolean) = edit { setFormScriptsOff(!on) }

    /** Every setting back to what the app ships with, as on a fresh install. */
    suspend fun reset() {
        val _ = store.updateData { StoredSettings.getDefaultInstance() }
    }

    private suspend fun edit(change: StoredSettings.Builder.() -> Unit) {
        store.updateData { it.toBuilder().apply(change).build() }
    }

    companion object {
        /** The settings file, in the app's private files folder. */
        fun file(context: Context): File = File(context.filesDir, "datastore/settings.pb")

        /** Settings stored in [file]; a damaged file is replaced by the defaults rather than stopping the app. */
        fun create(file: File, scope: CoroutineScope): SettingsRepository = SettingsRepository(
            DataStoreFactory.create(
                serializer = StoredSettingsSerializer,
                corruptionHandler = ReplaceFileCorruptionHandler { StoredSettings.getDefaultInstance() },
                scope = scope,
                produceFile = { file },
            ),
        )
    }
}

private fun StoredSettings.toSettings() = Settings(
    historyOff = historyOff,
    hideFromScreenshots = hideFromScreenshots,
    incognito = incognito,
    readingColors = ReadingColors(readingMode.toMode(), customColors()),
    readingOptions = ReadingOptions(volumeKeysTurnPages, keepScreenOn, orientationLock.toLock()),
    appearance = Appearance(theme.toTheme(), !wallpaperColorsOff),
    annotating = toAnnotating(),
    formScripts = !formScriptsOff,
)

private fun StoredSettingsOrBuilder.toAnnotating() = Annotating(
    stylusOnly = stylusOnly,
    author = Annotating.cut(authorName),
    styles = AnnotatingTool.entries.mapNotNull { tool -> toolStylesMap[tool.key]?.let { tool to it.toStyle(tool.shipped) } }.toMap(),
    textMark = AnnotatingTool.entries.firstOrNull { it.marksText && it.key == textMark } ?: AnnotatingTool.TextHighlight,
    shape = AnnotatingTool.entries.firstOrNull { it.drawsShape && it.key == shape } ?: AnnotatingTool.Rectangle,
    textBox = AnnotatingTool.entries.firstOrNull { it.writesText && it.key == textBox } ?: AnnotatingTool.TextBox,
    erasePartly = erasePartly,
    stamp = stamp.take(MAX_STAMP_NAME),
    stampDate = stampDate,
    signatureDate = signatureDate,
)

/** A style read field by field: a value no version writes (zero, out of range) reads as the tool's shipped one. */
private fun StoredToolStyle.toStyle(shipped: ToolStyle) = ToolStyle(
    color = if (color ushr ALPHA_SHIFT == OPAQUE_ALPHA) color and RGB else shipped.color,
    width = width.takeIf { it.isFinite() && it > 0f } ?: shipped.width,
    opacity = opacity.takeIf { it > 0f && it <= 1f } ?: shipped.opacity,
    fill = when {
        noFill -> null
        fill ushr ALPHA_SHIFT == OPAQUE_ALPHA -> fill and RGB
        else -> shipped.fill
    },
    lineStart = endingOf(lineStart) ?: shipped.lineStart,
    lineEnd = endingOf(lineEnd) ?: shipped.lineEnd,
    fontSize = fontSize.takeIf { it.isFinite() && it in ToolStyle.FONT_SIZES } ?: shipped.fontSize,
    icon = NoteIcon.entries.firstOrNull { it.name == icon } ?: shipped.icon,
    text = toTextStyle(shipped.text),
)

private fun StoredToolStyle.toTextStyle(shipped: PageTextStyle) = PageTextStyle(
    font = PageFont.of(font) ?: shipped.font,
    bold = bold,
    italic = italic,
    alignment = TextAlignment.entries.firstOrNull { it.name == alignment } ?: shipped.alignment,
)

private fun endingOf(name: String): LineEnding? = LineEnding.entries.firstOrNull { it.name == name }

private val ToolStyle.stored: StoredToolStyle
    get() = StoredToolStyle.newBuilder().setColor(OPAQUE or color).setWidth(width).setOpacity(opacity)
        .setNoFill(fill == null)
        .setFill(fill?.let { OPAQUE or it } ?: 0)
        .setLineStart(lineStart.name)
        .setLineEnd(lineEnd.name)
        .setFontSize(fontSize)
        .setIcon(icon.name)
        .setFont(text.font.key)
        .setBold(text.bold)
        .setItalic(text.italic)
        .setAlignment(text.alignment.name)
        .build()

private const val ALPHA_SHIFT = 24
private const val OPAQUE_ALPHA = 0xFF
private const val OPAQUE = -0x1000000
private const val RGB = 0xFFFFFF

/** Longer than any stamp name the viewer gives; a damaged file gives no longer one. */
private const val MAX_STAMP_NAME = 64

/** A theme this version does not know, written by a newer one, reads as the system's. */
private fun StoredTheme.toTheme(): Theme = when (this) {
    StoredTheme.THEME_LIGHT -> Theme.Light
    StoredTheme.THEME_DARK -> Theme.Dark
    StoredTheme.THEME_SYSTEM, StoredTheme.UNRECOGNIZED -> Theme.System
}

private val Theme.stored: StoredTheme
    get() = when (this) {
        Theme.System -> StoredTheme.THEME_SYSTEM
        Theme.Light -> StoredTheme.THEME_LIGHT
        Theme.Dark -> StoredTheme.THEME_DARK
    }

/** A lock this version does not know, written by a newer one, reads as none. */
private fun StoredOrientationLock.toLock(): OrientationLock = when (this) {
    StoredOrientationLock.ORIENTATION_LOCK_PORTRAIT -> OrientationLock.Portrait
    StoredOrientationLock.ORIENTATION_LOCK_LANDSCAPE -> OrientationLock.Landscape
    StoredOrientationLock.ORIENTATION_LOCK_REVERSE_PORTRAIT -> OrientationLock.ReversePortrait
    StoredOrientationLock.ORIENTATION_LOCK_REVERSE_LANDSCAPE -> OrientationLock.ReverseLandscape
    StoredOrientationLock.ORIENTATION_LOCK_OFF, StoredOrientationLock.UNRECOGNIZED -> OrientationLock.Off
}

private val OrientationLock.stored: StoredOrientationLock
    get() = when (this) {
        OrientationLock.Off -> StoredOrientationLock.ORIENTATION_LOCK_OFF
        OrientationLock.Portrait -> StoredOrientationLock.ORIENTATION_LOCK_PORTRAIT
        OrientationLock.Landscape -> StoredOrientationLock.ORIENTATION_LOCK_LANDSCAPE
        OrientationLock.ReversePortrait -> StoredOrientationLock.ORIENTATION_LOCK_REVERSE_PORTRAIT
        OrientationLock.ReverseLandscape -> StoredOrientationLock.ORIENTATION_LOCK_REVERSE_LANDSCAPE
    }

/** A mode this version does not know, written by a newer one, reads as the original colors. */
private fun StoredReadingMode.toMode(): ReadingMode = when (this) {
    StoredReadingMode.READING_MODE_NIGHT -> ReadingMode.Night
    StoredReadingMode.READING_MODE_SEPIA -> ReadingMode.Sepia
    StoredReadingMode.READING_MODE_CUSTOM -> ReadingMode.Custom
    StoredReadingMode.READING_MODE_ORIGINAL, StoredReadingMode.UNRECOGNIZED -> ReadingMode.Original
}

private val ReadingMode.stored: StoredReadingMode
    get() = when (this) {
        ReadingMode.Original -> StoredReadingMode.READING_MODE_ORIGINAL
        ReadingMode.Night -> StoredReadingMode.READING_MODE_NIGHT
        ReadingMode.Sepia -> StoredReadingMode.READING_MODE_SEPIA
        ReadingMode.Custom -> StoredReadingMode.READING_MODE_CUSTOM
    }

/** Colors that are not both opaque, as no version writes, read as the default ones. */
private fun StoredSettingsOrBuilder.customColors(): CustomColors? = try {
    if (customPaper == 0 && customInk == 0) null else CustomColors(customPaper, customInk)
} catch (@Suppress("SwallowedException") unusable: IllegalArgumentException) {
    null
}

private object StoredSettingsSerializer : Serializer<StoredSettings> {
    override val defaultValue: StoredSettings = StoredSettings.getDefaultInstance()

    override suspend fun readFrom(input: InputStream): StoredSettings = try {
        StoredSettings.parseFrom(input)
    } catch (e: InvalidProtocolBufferException) {
        throw CorruptionException("The settings file cannot be read", e)
    }

    override suspend fun writeTo(t: StoredSettings, output: OutputStream) = t.writeTo(output)
}
