// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.pocketspectra.data.BandPreset
import app.pocketspectra.data.Demod
import app.pocketspectra.data.formatBandwidth
import app.pocketspectra.data.formatFreq
import app.pocketspectra.i18n.tr
import app.pocketspectra.sdr.Radio

/**
 * Extras → Schnellwahl: the user's own quick-select entries. They show after the built-in ones
 * in Analog (and Pro) and, with the star, as their own entry in the navigation.
 */
@Composable
fun UserPresetsScreen() {
    val own by Radio.userPresets.collectAsState()
    var edit by remember { mutableStateOf<BandPreset?>(null) }
    var editOld by remember { mutableStateOf<BandPreset?>(null) }
    LazyColumn(
        Modifier.fillMaxWidth(),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item {
            Text(
                tr("Eigene Einträge erscheinen in Analog und Pro unter „Schnellwahl“. Mit dem Stern kommen sie unten in die Navigation."),
                color = TextDim, fontSize = Type.Label,
            )
            Text(
                tr("Einträge für einen Decoder erscheinen im Digital-Tab über dessen Spektrum."),
                color = TextDim, fontSize = Type.Label,
            )
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(onClick = {
                    editOld = null
                    edit = currentPreset()
                }, modifier = Modifier.weight(1f)) { FitText(tr("Aktuelle Einstellung")) }
                FilledTonalButton(onClick = {
                    editOld = null
                    edit = BandPreset("", "", 145_500_000, Demod.NFM, 12_500, custom = true)
                }, modifier = Modifier.weight(1f)) {
                    Icon(Icons.Default.Add, null)
                    FitText(tr("Neu"))
                }
            }
        }
        if (own.isEmpty()) item { Text(tr("Noch keine eigenen Einträge."), color = TextDim, fontSize = Type.Label) }
        itemsIndexed(own, key = { _, p -> p.nameDe }) { i, p ->
            Surface(color = Surface1, shape = RoundedCornerShape(Corner.M), modifier = Modifier.fillMaxWidth()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).padding(start = 12.dp, top = 8.dp, bottom = 8.dp)) {
                        Text(p.name, fontWeight = FontWeight.SemiBold, fontSize = Type.Body)
                        Text(
                            (if (p.decoder != null) listOf(p.hint, formatFreq(p.freq), digitalMode(p.decoder)?.title ?: p.decoder)
                            else listOf(p.hint, formatFreq(p.freq), p.demod.label, formatBandwidth(p.bandwidth))).filter { it.isNotBlank() }.joinToString(" · "),
                            color = TextDim, fontSize = Type.Hint,
                        )
                    }
                    IconButton(onClick = { Radio.moveUserPreset(p, -1) }, enabled = i > 0) { Icon(Icons.Default.KeyboardArrowUp, tr("Nach oben")) }
                    IconButton(onClick = { Radio.moveUserPreset(p, 1) }, enabled = i < own.size - 1) { Icon(Icons.Default.KeyboardArrowDown, tr("Nach unten")) }
                    IconButton(onClick = { editOld = p; edit = p }) { Icon(Icons.Default.Edit, tr("Bearbeiten")) }
                    if (p.decoder == null) FavoriteStar(bandFavoriteKey(p))
                }
            }
        }
    }
    edit?.let { p -> UserPresetDialog(p, editOld, onDismiss = { edit = null; editOld = null }) }
}

/** Decoders whose frequency can be set: only these can have quick-select entries. */
internal val TUNABLE_DECODERS: List<DigitalMode> get() = DIGITAL_MODES.filter { it.tune != null }

/**
 * A new entry from what runs now: a tunable decoder that receives (or is shown in Digital while
 * nothing receives) gives its frequency, otherwise the analog setting.
 */
internal fun currentPreset(): BandPreset {
    val a = Radio.analog.value
    val fn = Radio.function.value
    val m = TUNABLE_DECODERS.firstOrNull { fn in it.fns }
    val f = m?.let { Radio.frequencyOf(it.main) }
    return if (m != null && f != null) BandPreset("", "", f, a.demod, a.step, a.bandwidth, custom = true, decoder = m.id)
    else BandPreset("", "", a.freq, a.demod, a.step, a.bandwidth, custom = true)
}

/** Tunes what [p] names: a decoder's frequency (and shows it in Digital), or the analog setting. */
fun applyUserPreset(p: BandPreset) {
    val m = digitalMode(p.decoder)
    if (m?.tune != null) { DigitalNav.select(m.id); m.tune.invoke(p.freq) }
    else Radio.applyPreset(p.freq, p.demod, p.step, p.bandwidth)
}

/** Name, hint, frequency, target (Analog or a decoder), modulation, bandwidth and step of one entry; [old] null = a new one. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun UserPresetDialog(p: BandPreset, old: BandPreset?, onDismiss: () -> Unit) {
    var name by remember { mutableStateOf(p.nameDe) }
    var hint by remember { mutableStateOf(p.hintDe) }
    var mhz by remember { mutableStateOf(mhzOf(p.freq)) }
    var demod by remember { mutableStateOf(p.demod) }
    var bw by remember { mutableStateOf(p.bandwidth) }
    var step by remember { mutableStateOf(p.step) }
    var decoder by remember { mutableStateOf(p.decoder) }
    var error by remember { mutableStateOf<String?>(null) }
    val freq = parseFrequency(mhz, 6)
    val range = digitalMode(decoder)?.range ?: 1..2_000_000_000L
    // another own entry has this name: saving would replace it, so the field shows it as invalid
    val taken = Radio.userPresetNameTaken(name, old)
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Surface1,
        title = { Text(if (old == null) tr("Neuer Eintrag") else tr("Eintrag bearbeiten")) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(name, { name = it; error = null }, label = { Text(tr("Name")) }, singleLine = true, isError = taken)
                OutlinedTextField(hint, { hint = it }, label = { Text(tr("Hinweis (optional)")) }, singleLine = true)
                OutlinedTextField(
                    mhz, { mhz = it }, label = { Text(tr("Frequenz (MHz)")) }, singleLine = true,
                    isError = freq == null || freq !in range,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                )
                Text(tr("Für"), color = TextDim, fontSize = Type.Caption)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    FilterChip(selected = decoder == null, onClick = { decoder = null }, label = { Text(tr("Analog"), fontSize = Type.Caption, maxLines = 1, softWrap = false) })
                    TUNABLE_DECODERS.forEach { m ->
                        FilterChip(selected = decoder == m.id, onClick = { decoder = m.id }, label = { Text(m.title, fontSize = Type.Caption, maxLines = 1, softWrap = false) })
                    }
                }
                if (decoder == null) {
                Text(tr("Modulation"), color = TextDim, fontSize = Type.Caption)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Demod.entries.forEach { d ->
                        FilterChip(selected = demod == d, onClick = {
                            demod = d
                            if (bw !in d.bandwidths) bw = d.defaultBandwidth
                        }, label = { Text(d.label, fontSize = Type.Caption, maxLines = 1, softWrap = false) })
                    }
                }
                if (demod.bandwidths.size > 1) {
                    Text(tr("Bandbreite"), color = TextDim, fontSize = Type.Caption)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        demod.bandwidths.forEach { b ->
                            FilterChip(selected = bw == b, onClick = { bw = b }, label = { Text(formatBandwidth(b), fontSize = Type.Caption, maxLines = 1, softWrap = false) })
                        }
                    }
                }
                Text(tr("Schritt"), color = TextDim, fontSize = Type.Caption)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    STEPS.forEach { s ->
                        FilterChip(selected = step == s, onClick = { step = s }, label = { Text(formatBandwidth(s), fontSize = Type.Caption, maxLines = 1, softWrap = false) })
                    }
                }
                }
                error?.let { Text(it, color = Bad, fontSize = Type.Caption) }
            }
        },
        confirmButton = {
            TextButton(enabled = freq != null && freq in range && name.isNotBlank() && !taken, onClick = {
                val ok = Radio.saveUserPreset(BandPreset(name, hint, freq!!, demod, step, bw, custom = true, decoder = decoder), old)
                if (ok) onDismiss() else error = tr("Diesen Namen hat schon ein eingebauter Eintrag.")
            }) { Text(tr("Speichern")) }
        },
        dismissButton = {
            Row {
                if (old != null) TextButton(onClick = { Radio.deleteUserPreset(old); onDismiss() }) { Text(tr("Löschen"), color = Bad) }
                TextButton(onClick = onDismiss) { Text(tr("Abbrechen")) }
            }
        },
    )
}

/** Hz as a plain MHz number for the input field ("145,5", "7,1"). */
internal fun mhzOf(hz: Long): String =
    java.math.BigDecimal(hz).movePointLeft(6).stripTrailingZeros().toPlainString().let {
        if (app.pocketspectra.i18n.I18n.locale.language == "en" || app.pocketspectra.i18n.I18n.locale.language == "zh") it else it.replace('.', ',')
    }
