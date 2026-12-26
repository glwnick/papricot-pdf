// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.organize

import android.icu.util.LocaleData
import android.icu.util.ULocale
import eu.gn33.papricot.core.model.PageSize

/** The paper people print on where the reader is: A4, or Letter in the Americas. */
internal fun localPaper(): PageSize = LocaleData.getPaperSize(ULocale.getDefault()).let { if (it.width == LETTER_WIDTH_MM) LETTER else A4 }

internal val A4 = PageSize(width = 595.276f, height = 841.89f)
internal val LETTER = PageSize(width = 612f, height = 792f)

private const val LETTER_WIDTH_MM = 216
