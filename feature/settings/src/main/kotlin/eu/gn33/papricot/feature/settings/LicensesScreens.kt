// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.settings

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import eu.gn33.papricot.core.ui.ExternalLinkDialog
import eu.gn33.papricot.core.ui.LinkRow
import eu.gn33.papricot.core.ui.ListScreen
import eu.gn33.papricot.core.ui.screenMargin
import eu.gn33.papricot.core.ui.sectionHeading
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

/** Every component built into the app, by name (docs/adr/0030-settings-about-licenses.md); [onOpen] shows one. */
@Composable
fun ThirdPartyLicensesScreen(onBack: () -> Unit, onOpen: (name: String) -> Unit, modifier: Modifier = Modifier) {
    val components = rememberComponents()
    ListScreen(stringResource(R.string.licenses_title), onBack, modifier) {
        items(components.orEmpty(), key = { it.name }) { component ->
            val summary = if (component.version.isEmpty()) component.license else "${component.license} · ${component.version}"
            LinkRow(component.name, summary, { onOpen(component.name) })
        }
    }
}

/** One component: its version, license, website, the libraries it is made of, and its license texts. */
@Composable
fun ThirdPartyLicenseScreen(name: String, onBack: () -> Unit, modifier: Modifier = Modifier) {
    val component = rememberComponents()?.firstOrNull { it.name == name }
    val texts = rememberTexts(component?.texts.orEmpty())
    var openingWebsite by rememberSaveable { mutableStateOf(false) }
    val snackbars = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    ListScreen(name, onBack, modifier, snackbars) {
        if (component == null) return@ListScreen
        item(key = "license") { LicenseSummary(component) }
        item(key = "website") {
            LinkRow(stringResource(R.string.licenses_website), component.website.removePrefix("https://"), { openingWebsite = true })
        }
        if (component.libraries.isNotEmpty()) {
            sectionHeading(R.string.licenses_libraries)
            items(component.libraries, key = { "library-$it" }) { library ->
                Text(
                    library.substringBeforeLast(':') + "  " + library.substringAfterLast(':'),
                    style = MaterialTheme.typography.bodyMedium.copy(textDirection = TextDirection.Ltr),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = screenMargin(), vertical = 2.dp),
                )
            }
        }
        sectionHeading(R.string.licenses_text)
        licenseText(texts)
    }
    if (openingWebsite && component != null) {
        ExternalLinkDialog(
            component.website,
            onMessage = { message -> scope.launch { snackbars.showSnackbar(message) } },
            onClose = { openingWebsite = false },
        )
    }
}

/** The app's own license, the GNU Affero General Public License. */
@Composable
fun AppLicenseScreen(onBack: () -> Unit, modifier: Modifier = Modifier) {
    val texts = rememberTexts(listOf(ThirdPartyLicenses.APP_LICENSE))
    ListScreen(stringResource(R.string.about_license), onBack, modifier) {
        licenseText(texts)
    }
}

/** The license, the version and the notice the license asks for. */
@Composable
private fun LicenseSummary(component: Component) {
    Column(Modifier.padding(horizontal = screenMargin(), vertical = 8.dp)) {
        Text(component.license, style = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Ltr))
        if (component.version.isNotEmpty()) {
            Text(
                stringResource(R.string.licenses_version, component.version),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (component.notice.isNotEmpty()) {
            Text(
                component.notice,
                style = MaterialTheme.typography.bodyMedium.copy(lineBreak = LineBreak.Paragraph, textDirection = TextDirection.Ltr),
                modifier = Modifier.padding(top = 8.dp),
            )
        }
    }
}

/**
 * License texts, reflowed into blocks so they wrap to the screen ([LicenseText]), each block an item of the list, so a
 * long license scrolls smoothly; English, so always left to right. Null while being read; a text that cannot be read
 * says so.
 */
private fun LazyListScope.licenseText(texts: List<List<LicenseBlock>?>?) {
    texts?.forEachIndexed { textIndex, blocks ->
        if (blocks == null) {
            // The app's own words, in the reader's language and its direction.
            item(key = "unreadable-$textIndex") {
                Block(
                    stringResource(R.string.licenses_unreadable),
                    MaterialTheme.typography.bodyMedium,
                    direction = TextDirection.Unspecified
                )
            }
            return@forEachIndexed
        }
        itemsIndexed(blocks, key = { index, _ -> "text-$textIndex-$index" }) { index, block ->
            val top = if (index == 0 && textIndex > 0) 24.dp else 0.dp
            when (block) {
                is LicenseBlock.Heading -> Block(
                    block.text,
                    MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Medium),
                    Modifier
                        .padding(top = top + 8.dp)
                        .semantics { heading() },
                )
                is LicenseBlock.Paragraph -> Block(block.text, MaterialTheme.typography.bodyMedium, Modifier.padding(top = top))
                is LicenseBlock.Preformatted -> SelectionContainer(
                    Modifier
                        .padding(top = top)
                        .horizontalScroll(rememberScrollState()),
                ) {
                    Text(
                        block.text,
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontFamily = FontFamily.Monospace,
                            textDirection = TextDirection.Ltr
                        ),
                        softWrap = false,
                        modifier = Modifier.padding(horizontal = screenMargin(), vertical = 6.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun Block(text: String, style: TextStyle, modifier: Modifier = Modifier, direction: TextDirection = TextDirection.Ltr) {
    SelectionContainer(modifier) {
        Text(
            text,
            style = style.copy(lineBreak = LineBreak.Paragraph, textDirection = direction),
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = screenMargin(), vertical = 6.dp),
        )
    }
}

@Composable
private fun rememberComponents(): List<Component>? {
    val assets = LocalContext.current.assets
    val components by produceState<List<Component>?>(null, assets) {
        value = withContext(Dispatchers.IO) { ThirdPartyLicenses.components(assets) }
    }
    return components
}

/** The blocks of each text in [names], in order; null for one that cannot be read, and null for all while reading. */
@Composable
private fun rememberTexts(names: List<String>): List<List<LicenseBlock>?>? {
    val assets = LocalContext.current.assets
    val texts by produceState<List<List<LicenseBlock>?>?>(null, assets, names) {
        value = if (names.isEmpty()) {
            null
        } else {
            withContext(Dispatchers.Default) {
                names.map { name ->
                    try {
                        LicenseText.blocks(withContext(Dispatchers.IO) { ThirdPartyLicenses.text(assets, name) })
                    } catch (@Suppress("SwallowedException") missing: IOException) {
                        null
                    }
                }
            }
        }
    }
    return texts
}
