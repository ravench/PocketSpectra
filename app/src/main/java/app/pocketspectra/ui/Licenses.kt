// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.pocketspectra.data.LicensedComponent
import app.pocketspectra.data.Licenses
import app.pocketspectra.i18n.tr

// "Lizenzen": every component in the APK or the Linux package with its licence, copyright lines and notices, the full
// licence texts and where the source code is. The list is assets/licenses.json; the licence texts
// (repository folder LICENSES/) and the notices are assets too. Names, copyright lines and licence
// texts are shown as they are, in no language but their own.

/** The list of the app, or null when the asset cannot be read (then the screen says so). */
@Composable
fun rememberLicenses(): Licenses? {
    val ctx = LocalContext.current
    return remember { runCatching { Licenses.load(ctx) }.getOrNull() }
}

/** The sentence that names the licence of the app, e.g. version "2" for GPL-2.0-or-later. */
fun appLicenseSentence(l: Licenses?): String {
    val id = l?.projectLicense ?: "GPL"
    return tr("Freie Software unter der GNU General Public License, Version {0} oder später ({1}). Du darfst die App nutzen, weitergeben und verändern; der Quellcode gehört dazu. Sie wird ohne jede Gewährleistung bereitgestellt.",
        id.substringAfter("GPL-", "").substringBefore("."), id)
}

private fun kindTitle(kind: String) = when (kind) {
    "app" -> tr("In der App enthalten")
    "tool" -> tr("Mitgelieferte Programme")
    "library" -> tr("Bibliotheken")
    else -> tr("Daten")
}

private fun asset(ctx: Context, name: String): String =
    runCatching { ctx.assets.open(name).bufferedReader().use { it.readText() } }.getOrDefault("")

private fun open(ctx: Context, url: String) {
    runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
}

/** Full-screen frame of both dialogs: title with close button, then the list, at most 640 dp wide. */
@Composable
private fun LicenseFrame(title: String, onDismiss: () -> Unit, content: LazyListScope.() -> Unit) {
    FullScreenDialog(onDismiss) {
        Surface(color = Bg, modifier = Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                LazyColumn(
                    Modifier.fillMaxHeight().widthIn(max = 640.dp).fillMaxWidth(),
                    contentPadding = PaddingValues(20.dp),
                ) {
                    item(key = "title") {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(title, fontSize = Type.Heading, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                            IconButton(onClick = onDismiss) { Icon(Icons.Default.Close, tr("Schließen")) }
                        }
                    }
                    content()
                }
            }
        }
    }
}

/** "Lizenzen": the app's own licence, the source code, one row per component; a tap opens its texts. */
@Composable
fun LicensesDialog(onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val lic = rememberLicenses()
    var shown by rememberSaveable { mutableStateOf<String?>(null) }
    LicenseFrame(tr("Lizenzen"), onDismiss) {
        item(key = "app") {
            Column {
                Text(appLicenseSentence(lic), fontSize = Type.Label, color = TextDim)
                Text(
                    tr("Der eigene Code von Pocket Spectra steht unter GPL-2.0-or-later. Die enthaltenen Komponenten haben eigene Lizenzen, einige GPL-3.0-or-later; sie stehen unten einzeln."),
                    fontSize = Type.Label, color = TextDim, modifier = Modifier.padding(top = 8.dp),
                )
                SectionTitle(tr("Quellcode"))
                Text(
                    tr("Der vollständige Quellcode zu dieser App liegt in diesem Repository – auch der der mitgelieferten Programme rtl_433, dump1090, multimon-ng, meteor_demod und meteor_decode und die Skripte zum Bauen:"),
                    fontSize = Type.Label, color = TextDim,
                )
                if (lic != null) {
                    Text(
                        lic.source, color = Accent, fontSize = Type.Body,
                        modifier = Modifier.clickable { open(ctx, lic.source) }.padding(vertical = 10.dp),
                    )
                }
                Text(tr("Tippe auf einen Eintrag für Hinweise und Lizenztext."), fontSize = Type.Caption, color = TextDim)
            }
        }
        if (lic == null) item(key = "missing") { Text(tr("Die Liste der Komponenten fehlt in dieser Version."), color = Bad) }
        for (kind in Licenses.KINDS) {
            val list = lic?.components.orEmpty().filter { it.kind == kind }
            if (list.isEmpty()) continue
            item(key = "kind-$kind") { SectionTitle(kindTitle(kind)) }
            items(list, key = { it.id }) { c -> ComponentRow(c) { shown = c.id } }
        }
    }
    lic?.component(shown ?: "")?.let { c -> ComponentDialog(lic, c) { shown = null } }
}

@Composable
private fun ComponentRow(c: LicensedComponent, onClick: () -> Unit) {
    Surface(
        color = Surface1, shape = RoundedCornerShape(Corner.M),
        modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp).clickable(onClick = onClick),
    ) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            Text(c.name, fontSize = Type.Body, fontWeight = FontWeight.SemiBold)
            if (c.version != "–") Text(tr("Version {0}", c.version), fontSize = Type.Caption, color = TextDim)
            Text(c.license, fontSize = Type.Caption, color = Accent)
            if (c.copyright.isNotEmpty()) {
                Text(c.copyright.joinToString("\n"), fontSize = Type.Caption, color = TextDim, maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
            c.notice?.let { Text(it, fontSize = Type.Caption, color = TextDim, maxLines = 3, overflow = TextOverflow.Ellipsis) }
        }
    }
}

/** One component in full: all copyright lines, its notices word for word, then every licence text. */
@Composable
internal fun ComponentDialog(lic: Licenses, c: LicensedComponent, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val notice = remember(c.id) { c.noticeFile?.let { asset(ctx, it) }.orEmpty() }
    // licence texts are hard-wrapped at 80 columns: one item per paragraph, re-wrapped to the screen
    val texts = remember(c.id) {
        c.licenseIds.mapNotNull { id -> lic.texts[id]?.let { id to paragraphs(asset(ctx, it)) } }
    }
    LicenseFrame(c.name, onDismiss) {
        item(key = "meta") {
            Column {
                if (c.version != "–") Text(tr("Version {0}", c.version), fontSize = Type.Label, color = TextDim)
                Text(c.license, fontSize = Type.Label, color = Accent)
                Text(c.url, fontSize = Type.Label, color = Accent, modifier = Modifier.clickable { open(ctx, c.url) }.padding(vertical = 8.dp))
                c.copyright.forEach { Text(it, fontSize = Type.Label) }
                c.notice?.let { Text(it, fontSize = Type.Label, modifier = Modifier.padding(top = 8.dp)) }
            }
        }
        if (notice.isNotBlank()) {
            item(key = "notice-title") { SectionTitle(tr("Hinweise der Komponente")) }
            item(key = "notice") {
                Text(
                    notice, fontSize = Type.Hint, fontFamily = FontFamily.Monospace, softWrap = false,
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                )
            }
        }
        for ((id, paras) in texts) {
            // not SectionTitle: it would turn the identifier into capitals
            item(key = "text-$id") {
                Text(tr("Lizenztext {0}", id), fontSize = Type.Title, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 18.dp, bottom = 8.dp))
            }
            itemsIndexed(paras, key = { i, _ -> "text-$id-$i" }) { _, p ->
                Text(p, fontSize = Type.Caption, color = TextDim, modifier = Modifier.padding(bottom = 8.dp))
            }
        }
    }
}

/** Paragraphs of a licence text (split at empty lines), each joined to one line for re-wrapping. */
internal fun paragraphs(text: String): List<String> =
    text.split(Regex("""\n[ \t]*\n""")).map { p -> p.lines().joinToString(" ") { it.trim() }.trim() }.filter { it.isNotEmpty() }
