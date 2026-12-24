// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import android.content.Context
import android.icu.text.DateFormat
import android.icu.util.LocaleData
import android.icu.util.ULocale
import android.text.format.DateUtils
import android.text.format.Formatter
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import eu.gn33.papricot.core.model.DocumentSecurity
import eu.gn33.papricot.core.model.EncryptionMethod
import eu.gn33.papricot.core.model.PageSize
import eu.gn33.papricot.core.model.XfaForm
import eu.gn33.papricot.feature.viewer.canvas.pageName
import java.text.NumberFormat
import java.time.ZoneId
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

/** Test tag of the document properties sheet. */
internal const val PROPERTIES_SHEET_TAG: String = "properties_sheet"

/**
 * The properties of [document] (ADR 0027): what its information dictionary says, its file, pages and protection. A page
 * size is the one of the page the reader is on ([page]) when pages differ. Values can be selected and copied.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PropertiesSheet(document: ShownDocument, page: () -> Int, onDismiss: () -> Unit) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag(PROPERTIES_SHEET_TAG),
        // Hidden until shown, then only fully open: no half-open stop, the list scrolls instead.
        sheetState = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded)),
        // The sheet reaches the bottom edge, and its content keeps clear of the navigation bar itself: with the default,
        // the sheet stops above the bar and leaves there a strip of its scrim, too small a target to tap.
        contentWindowInsets = { BottomSheetDefaults.modalWindowInsets.only(WindowInsetsSides.Top) },
    ) {
        SelectionContainer {
            Column(
                modifier = Modifier
                    .verticalScroll(rememberScrollState())
                    .navigationBarsPadding()
                    .padding(bottom = 16.dp),
            ) {
                Text(
                    text = stringResource(R.string.viewer_properties),
                    modifier = Modifier
                        .padding(horizontal = 24.dp)
                        .semantics { heading() },
                    style = MaterialTheme.typography.titleLarge,
                )
                for (section in propertySections(document, page())) {
                    if (section.rows.isNotEmpty()) Section(section)
                }
            }
        }
    }
}

/** A titled group of properties. */
private class PropertySection(val title: Int, val rows: List<Property>)

/**
 * A row: its [label], its [value], and a [note] under it, if any. A value the document gives ([isDocumentText]) keeps its
 * own direction, as the document's text does everywhere (docs/design.md section 10).
 */
private class Property(val label: Int, val value: String, val note: String? = null, val isDocumentText: Boolean = false)

@Composable
private fun propertySections(document: ShownDocument, page: Int): List<PropertySection> {
    val context = LocalContext.current
    val locale = LocalConfiguration.current.locales[0]
    val info = document.properties.info
    val metadata = info.metadata
    val text = { label: Int, value: String? -> value.nonBlank()?.let { Property(label, it, isDocumentText = true) } }
    val date = { label: Int, value: String? -> value.nonBlank()?.let { readableDate(label, it, context, locale) } }
    val described = listOfNotNull(
        text(R.string.viewer_properties_title, metadata.title),
        text(R.string.viewer_properties_author, metadata.author),
        text(R.string.viewer_properties_subject, metadata.subject),
        text(R.string.viewer_properties_keywords, metadata.keywords),
        date(R.string.viewer_properties_created, metadata.creationDate),
        date(R.string.viewer_properties_modified, metadata.modificationDate),
        text(R.string.viewer_properties_creator, metadata.creator),
        text(R.string.viewer_properties_producer, metadata.producer),
    )
    val file = listOfNotNull(
        Property(R.string.viewer_properties_file_name, document.name, isDocumentText = true),
        Property(R.string.viewer_properties_file_size, fileSize(document.properties.fileSize, context, locale)),
        info.version?.let { Property(R.string.viewer_properties_version, it.toString()) },
        when (info.xfa) {
            XfaForm.None -> null
            XfaForm.Static -> Property(R.string.viewer_properties_form, stringResource(R.string.viewer_properties_form_xfa))
            XfaForm.Dynamic -> Property(R.string.viewer_properties_form, stringResource(R.string.viewer_properties_form_xfa_only))
        },
        Property(R.string.viewer_properties_pages, NumberFormat.getIntegerInstance(locale).format(document.pageCount)),
        pageSize(document, page, context, locale),
    )
    return listOf(
        PropertySection(R.string.viewer_properties_document, described),
        PropertySection(R.string.viewer_properties_file, file),
        PropertySection(R.string.viewer_properties_security, security(info.security, context)),
    )
}

@Composable
private fun Section(section: PropertySection) {
    Text(
        text = stringResource(section.title),
        modifier = Modifier
            .padding(horizontal = 24.dp)
            .padding(top = 16.dp, bottom = 4.dp)
            .semantics { heading() },
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
    )
    // The document's own text keeps its direction, but starts where the sheet's text does.
    val start = if (LocalLayoutDirection.current == LayoutDirection.Rtl) TextAlign.Right else TextAlign.Left
    val documentText = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Content, textAlign = start)
    for (row in section.rows) {
        // Read as one: the label, then its value.
        Column(
            Modifier
                .fillMaxWidth()
                .semantics(mergeDescendants = true) {}
                .padding(horizontal = 24.dp, vertical = 8.dp),
        ) {
            Text(stringResource(row.label), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(
                row.value,
                style = if (row.isDocumentText) documentText else MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )
            row.note?.let {
                Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/**
 * A PDF date in the reader's own format and time zone, saying no more than the file does (a year alone is not the first
 * of January), or as the document writes it if it is not a date.
 */
private fun readableDate(label: Int, raw: String, context: Context, locale: Locale): Property {
    val date = PdfDate.parse(raw, ZoneId.systemDefault()) ?: return Property(label, raw, isDocumentText = true)
    val dayFlags = DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_YEAR
    val text = when (date.precision) {
        PdfDate.Precision.Time -> DateUtils.formatDateTime(context, date.epochMillis, dayFlags or DateUtils.FORMAT_SHOW_TIME)
        PdfDate.Precision.Day -> DateUtils.formatDateTime(context, date.epochMillis, dayFlags)
        PdfDate.Precision.Month -> DateFormat.getInstanceForSkeleton(DateFormat.YEAR_MONTH, locale).format(Date(date.epochMillis))
        PdfDate.Precision.Year -> DateFormat.getInstanceForSkeleton(DateFormat.YEAR, locale).format(Date(date.epochMillis))
    }
    return Property(label, text)
}

/** A size such as "1.2 MB (1,234,567 bytes)", or only the bytes when there are few. */
private fun fileSize(bytes: Long, context: Context, locale: Locale): String {
    val quantity = bytes.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    val exact = context.resources.getQuantityString(
        R.plurals.viewer_properties_bytes,
        quantity,
        NumberFormat.getIntegerInstance(locale).format(bytes),
    )
    if (bytes < BYTES_SHOWN_ALONE) return exact
    return context.getString(R.string.viewer_properties_file_size_value, Formatter.formatFileSize(context, bytes), exact)
}

/**
 * The size of the [page] the reader is on, in millimeters or inches as is usual where they live, with the paper's
 * name if it is a standard one, or that it is not known for a page too damaged to be read; when the pages read differ
 * in size, a note says so. Only sizes read from the document count, never the estimates the layout uses for the rest.
 */
private fun pageSize(document: ShownDocument, page: Int, context: Context, locale: Locale): Property {
    val sizes = document.readSizes
    val shown = page.coerceIn(sizes.indices)
    val size = sizes[shown]
    val value = if (size == null) {
        context.getString(R.string.viewer_properties_page_size_unknown)
    } else {
        val dimensions = dimensions(size, context, locale)
        val paper = Paper.of(size)?.let { paperName(it, context) }
        if (paper == null) dimensions else context.getString(R.string.viewer_properties_paper, paper, dimensions)
    }
    val differ = !sameSize(sizes.filterNotNull())
    val note = if (differ) context.getString(R.string.viewer_properties_sizes_differ, pageName(shown, document.pageLabels)) else null
    return Property(R.string.viewer_properties_page_size, value, note)
}

private fun dimensions(size: PageSize, context: Context, locale: Locale): String {
    val numbers = NumberFormat.getInstance(locale)
    return if (LocaleData.getMeasurementSystem(ULocale.forLocale(locale)) == LocaleData.MeasurementSystem.US) {
        numbers.maximumFractionDigits = 2
        context.getString(R.string.viewer_properties_inches, numbers.format(inches(size.width)), numbers.format(inches(size.height)))
    } else {
        val width = numbers.format(millimeters(size.width).roundToInt())
        context.getString(R.string.viewer_properties_mm, width, numbers.format(millimeters(size.height).roundToInt()))
    }
}

/** ISO sizes keep their names in every language; the North American ones are translated. */
private fun paperName(paper: Paper, context: Context): String = when (paper) {
    Paper.A3, Paper.A4, Paper.A5 -> paper.name
    Paper.Letter -> context.getString(R.string.viewer_properties_letter)
    Paper.Legal -> context.getString(R.string.viewer_properties_legal)
    Paper.Tabloid -> context.getString(R.string.viewer_properties_tabloid)
}

/** How the document is encrypted and, if it is, what its author does not allow, one restriction a line. */
private fun security(security: DocumentSecurity, context: Context): List<Property> {
    val encryption = security.encryption
        ?: return listOf(Property(R.string.viewer_properties_encryption, context.getString(R.string.viewer_properties_not_encrypted)))
    val method = when (encryption.method) {
        EncryptionMethod.Aes -> context.getString(R.string.viewer_properties_aes)
        EncryptionMethod.Rc4 -> context.getString(R.string.viewer_properties_rc4)
        EncryptionMethod.Unknown -> null
    }
    val described = when {
        method == null -> context.getString(R.string.viewer_properties_encryption_unknown)
        encryption.keyBits == null -> method
        else -> context.getString(R.string.viewer_properties_encryption_key, method, encryption.keyBits)
    }
    val restrictions = restrictions(security.denied).map(context::getString)
    return listOf(
        Property(R.string.viewer_properties_encryption, described),
        Property(
            R.string.viewer_properties_restrictions,
            restrictions.ifEmpty { listOf(context.getString(R.string.viewer_properties_no_restrictions)) }.joinToString("\n"),
        ),
    )
}

/** This text without the spaces around it, or null if nothing is left. */
private fun String?.nonBlank(): String? = this?.trim()?.takeIf { it.isNotEmpty() }

/** Below this, a file's size is given in bytes only. */
private const val BYTES_SHOWN_ALONE = 1000L
