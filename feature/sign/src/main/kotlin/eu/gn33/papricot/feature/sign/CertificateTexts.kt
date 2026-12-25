// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.sign

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import eu.gn33.papricot.core.signing.SavedCertificate
import eu.gn33.papricot.core.signing.isSelfSigned
import eu.gn33.papricot.core.signing.issuerName
import eu.gn33.papricot.core.signing.subjectName
import java.security.cert.X509Certificate
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Date

/** Whose [certificate] it is, as lists name it. */
@Composable
internal fun certificateTitle(certificate: SavedCertificate): String = certificateTitle(certificate.certificate)

@Composable
internal fun certificateTitle(certificate: X509Certificate): String =
    certificate.subjectName.shown.ifEmpty { stringResource(R.string.sign_certificate_unnamed) }

/** Who vouches for [certificate] and until when it counts, on one line each. */
@Composable
internal fun certificateSummary(certificate: SavedCertificate, now: Instant): String = certificateSummary(certificate.certificate, now)

@Composable
internal fun certificateSummary(own: X509Certificate, now: Instant): String {
    val issuer = own.issuerName.shown
    val from = when {
        own.isSelfSigned -> stringResource(R.string.sign_certificate_self)
        issuer.isEmpty() -> stringResource(R.string.sign_certificate_issuer_unnamed)
        else -> stringResource(R.string.sign_certificate_from, issuer)
    }
    return from + "\n" + validity(own.notBefore, own.notAfter, now)
}

@Composable
private fun validity(start: Date, end: Date, now: Instant): String = when {
    now > end.toInstant() -> stringResource(R.string.sign_certificate_expired, shownDate(end))
    now < start.toInstant() -> stringResource(R.string.sign_certificate_early, shownDate(start))
    else -> stringResource(R.string.sign_certificate_until, shownDate(end))
}

@Composable
internal fun shownDate(date: Date): String {
    val locale = LocalConfiguration.current.locales[0]
    return DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG).withLocale(locale).format(date.toInstant().atZone(ZoneId.systemDefault()))
}
