// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.sign

import android.content.res.Resources
import eu.gn33.papricot.core.engine.api.SignatureAppearance
import eu.gn33.papricot.core.signing.SavedCertificate
import eu.gn33.papricot.core.signing.subjectName
import eu.gn33.papricot.core.storage.StampPicture
import java.text.DateFormat
import java.util.Date

/** What a signature made with [certificate] at [time] shows: whose it is, when it was made, and the [reason] and [location] if given. */
internal class SignatureWords(
    private val certificate: SavedCertificate,
    val reason: String,
    val location: String,
    private val time: Date,
) {
    fun appearance(picture: StampPicture?, resources: Resources): SignatureAppearance {
        val name = certificate.certificate.subjectName.shown.trim().ifEmpty { resources.getString(R.string.sign_certificate_unnamed) }
        val lines = listOfNotNull(
            name,
            resources.getString(R.string.sign_document_line_date, shown(time, resources)),
            reason.ifEmpty { null }?.let { resources.getString(R.string.sign_document_line_reason, it) },
            location.ifEmpty { null }?.let { resources.getString(R.string.sign_document_line_location, it) },
        )
        return SignatureAppearance(picture?.bytes, lines.map { it.take(SignatureAppearance.MAX_LINE) })
    }

    /** The time as the user's language writes it; in numbers where that takes ideographs, as the file carries their font. */
    private fun shown(time: Date, resources: Resources): String {
        val locale = resources.configuration.locales[0]
        fun written(style: Int) = DateFormat.getDateTimeInstance(style, DateFormat.SHORT, locale).format(time)
        val medium = written(DateFormat.MEDIUM)
        return if (medium.any { Character.isIdeographic(it.code) }) written(DateFormat.SHORT) else medium
    }
}
