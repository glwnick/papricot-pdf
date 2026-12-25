// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.sign

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.unit.dp
import eu.gn33.papricot.core.signing.SavedCertificate
import eu.gn33.papricot.core.ui.LinkRow
import eu.gn33.papricot.core.ui.screenMargin
import java.time.Instant

/** Test tag of the sheet a certificate is chosen in. */
const val CERTIFICATE_SHEET_TAG: String = "certificate_sheet"

/** Choosing which of [certificates] to sign with, [chosen] being the one now; [onManage] leads to adding more. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CertificateSheet(
    certificates: List<SavedCertificate>,
    chosen: SavedCertificate?,
    onChoose: (SavedCertificate) -> Unit,
    onManage: () -> Unit,
    onDismiss: () -> Unit,
) {
    val now = remember { Instant.now() }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag(CERTIFICATE_SHEET_TAG),
        sheetState = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded)),
        contentWindowInsets = { BottomSheetDefaults.modalWindowInsets.only(WindowInsetsSides.Top) },
    ) {
        Column(Modifier.navigationBarsPadding()) {
            Text(
                stringResource(R.string.sign_document_certificate_choose),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier
                    .padding(horizontal = screenMargin())
                    .padding(bottom = 8.dp)
                    .semantics { heading() },
            )
            LazyColumn(
                Modifier
                    .weight(1f, fill = false)
                    .selectableGroup(),
                contentPadding = PaddingValues(bottom = 16.dp),
            ) {
                items(certificates, key = { it.id }) { CertificateChoice(it, it.id == chosen?.id, now) { onChoose(it) } }
                item(key = "manage") { LinkRow(stringResource(R.string.sign_document_certificate_manage), null, onManage) }
            }
        }
    }
}

/** One certificate to choose; one that does not count now cannot be, and says why. */
@Composable
private fun CertificateChoice(certificate: SavedCertificate, isChosen: Boolean, now: Instant, onChoose: () -> Unit) {
    val counts = certificate.isValidAt(now)
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .selectable(isChosen, enabled = counts, role = Role.RadioButton, onClick = onChoose)
            .padding(horizontal = screenMargin(), vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = isChosen, onClick = null, enabled = counts)
        Column(Modifier.padding(start = 16.dp)) {
            Text(certificateTitle(certificate), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
            Text(
                certificateSummary(certificate, now),
                style = MaterialTheme.typography.bodyMedium.copy(lineBreak = LineBreak.Paragraph),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
