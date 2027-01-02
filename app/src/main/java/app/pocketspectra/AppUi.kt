// SPDX-License-Identifier: GPL-2.0-or-later
/*
 * Frame of the UI, the same on Android and Linux: the six main areas (tabs), the navigation for
 * phone / phone landscape / tablet (and desktop window), the device hint and the settings sheet.
 * The screens of the individual areas live in ui/; the Android activity is in MainActivity.kt.
 */
package app.pocketspectra

import app.pocketspectra.i18n.tr

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Flight
import androidx.compose.material.icons.filled.Usb
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Radio
import androidx.compose.material.icons.filled.Sensors
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Sms
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.pocketspectra.sdr.DeviceState
import app.pocketspectra.sdr.Function
import app.pocketspectra.sdr.Radio
import app.pocketspectra.ui.AccentDim
import app.pocketspectra.ui.AdsbScreen
import app.pocketspectra.ui.Bg
import app.pocketspectra.ui.Bad
import app.pocketspectra.ui.DabScreen
import app.pocketspectra.ui.DeviceHint
import app.pocketspectra.ui.DigitalScreen
import app.pocketspectra.ui.Good
import app.pocketspectra.ui.ReportButton
import app.pocketspectra.ui.SettingsSheet
import app.pocketspectra.ui.Surface1
import app.pocketspectra.ui.TextDim
import app.pocketspectra.ui.TextMain
import app.pocketspectra.ui.Warn

/** One main area: title, icon and the functions that count as "running in this tab" (for the dot). */
private data class Tab(val key: String, val title: String, val icon: androidx.compose.ui.graphics.vector.ImageVector, val fns: Set<Function>)

/** A page asked for from outside the screens (a widget); [App] goes there and clears it. */
internal object AppNav {
    const val SATELLITES = "satellites"
    const val EXTRAS = "extras"
    /** followed by the decoder's id */
    const val DECODER = "decoder:"
    val open = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)
}

/** Analog, Digital, the favourite decoders (Prefs.digitalFavorites), Extras. */
private fun tabs(favorites: List<String>): List<Tab> = buildList {
    add(Tab(TAB_ANALOG, tr("Analog"), Icons.Default.Tune, setOf(Function.RADIO)))
    add(Tab(TAB_DIGITAL, tr("Digital"), Icons.Default.Sms, app.pocketspectra.ui.DIGITAL_MODES.flatMap { it.fns }.toSet()))
    favorites.forEach { id ->
        app.pocketspectra.ui.digitalMode(id)?.let { add(Tab(TAB_FAV + id, it.title, it.icon, it.fns)) }
        app.pocketspectra.ui.bandFavorite(id)?.let { add(Tab(TAB_FAV + id, it.name, Icons.Default.GraphicEq, emptySet())) }
    }
    add(Tab(TAB_EXTRAS, tr("Extras"), Icons.Default.Build, emptySet()))
}
/**
 * Where the tab [key] goes when it is no longer in the navigation (its favourite was taken out):
 * an analog band to Analog, a decoder to Digital with that decoder (second), else Analog.
 */
internal fun fallbackTab(key: String): Pair<String, String?> = when {
    key.startsWith(TAB_FAV + "band:") -> TAB_ANALOG to null
    key.startsWith(TAB_FAV) -> TAB_DIGITAL to key.removePrefix(TAB_FAV).takeIf { app.pocketspectra.ui.digitalMode(it) != null }
    else -> TAB_ANALOG to null
}
private const val TAB_ANALOG = "analog"
private const val TAB_DIGITAL = "digital"
private const val TAB_FAV = "fav:"
/** The Extras tab, which works without a stick. */
private const val TAB_EXTRAS = "extras"

/** Screen classes: the layout adapts to the window, from a small phone up to a tablet in landscape. */
internal enum class Layout { PHONE, PHONE_LANDSCAPE, TABLET }

/**
 * Root composable: picks the navigation for the window size (bottom bar, compact side rail or
 * labelled navigation rail), shows onboarding on first start and the settings sheet.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun App() {
    // the stored decoder, favourites and developer mode load once, before the first read: the first
    // frame already has the favourite tabs (a stored favourite tab opens directly, not Digital first)
    val favorites by remember {
        app.pocketspectra.ui.DigitalNav.load(Radio.function.value)
        app.pocketspectra.ui.DevPanelState.load()
        app.pocketspectra.ui.DigitalNav.favorites
    }.collectAsState()
    var tabKey by rememberSaveable { mutableStateOf(Radio.prefs.mainView) }
    val tabs = tabs(favorites)
    // a favourite taken out of the navigation: back to its area
    val tab = tabs.firstOrNull { it.key == tabKey }?.key ?: fallbackTab(tabKey).first
    LaunchedEffect(tab, tabKey) {
        if (tab != tabKey) {
            // Digital shows the decoder that was open; the way back is kept, so starring it again
            // later does not jump to its tab
            fallbackTab(tabKey).second?.let { app.pocketspectra.ui.DigitalNav.select(it) }
            tabKey = tab
            Radio.prefs.mainView = tab
        }
    }
    val asked by AppNav.open.collectAsState()
    LaunchedEffect(asked) {
        when (asked) {
            AppNav.SATELLITES -> { app.pocketspectra.ui.DigitalNav.select("SAT"); tabKey = TAB_DIGITAL; Radio.prefs.mainView = TAB_DIGITAL }
            AppNav.EXTRAS -> { tabKey = TAB_EXTRAS; Radio.prefs.mainView = TAB_EXTRAS }
            else -> asked?.takeIf { it.startsWith(AppNav.DECODER) }?.let { app.pocketspectra.ui.DigitalNav.select(it.removePrefix(AppNav.DECODER)); tabKey = TAB_DIGITAL; Radio.prefs.mainView = TAB_DIGITAL }
        }
        AppNav.open.value = null
    }
    var showSettings by rememberSaveable { mutableStateOf(false) }
    var intro by rememberSaveable { mutableStateOf(!Radio.prefs.onboardingDone) }
    var lastExit by remember { mutableStateOf(Diagnostics.unseenAbnormalExit()) }
    val device by Radio.device.collectAsState()
    val fn by Radio.function.collectAsState()
    val selectTab: (String) -> Unit = {
        val again = it == tabKey
        tabKey = it; Radio.prefs.mainView = it
        app.pocketspectra.ui.BandNav.onTab(it == TAB_ANALOG, it == TAB_DIGITAL, again, app.pocketspectra.ui.DIGITAL_MODES.any { m -> Radio.function.value in m.fns })
        // an analog band as favourite: the radio on that band, but only when nothing else is
        // receiving (a decoder or a satellite pass is not ended by a look at the tab) and not on a
        // second tap (that would throw away the tuning inside the band)
        val running = Radio.function.value
        if (!again && (running == app.pocketspectra.sdr.Function.IDLE || running == app.pocketspectra.sdr.Function.RADIO)) {
            app.pocketspectra.ui.bandFavorite(it.removePrefix(TAB_FAV))?.let { p -> Radio.applyPreset(p.freq, p.demod, p.step, p.bandwidth) }
        }
    }

    val cfg = androidx.compose.ui.platform.LocalConfiguration.current
    val layout = when {
        // held upright a tablet has the navigation at the bottom and the whole width for the spectrum
        app.pocketspectra.ui.tallTablet(cfg.screenWidthDp, cfg.screenHeightDp) -> Layout.PHONE
        cfg.screenWidthDp >= 600 && cfg.screenHeightDp >= 480 -> Layout.TABLET
        cfg.screenWidthDp > cfg.screenHeightDp -> Layout.PHONE_LANDSCAPE
        else -> Layout.PHONE
    }
    // wide windows (phone or tablet held sideways) get the large spectrum view in the radio
    val wide = cfg.screenWidthDp > cfg.screenHeightDp && cfg.screenWidthDp >= 600

    val snr by Radio.snr.collectAsState()
    // the screen moves with its state between the two navigation frames below: the activity handles
    // a rotation itself, and a second call site would start every screen afresh (an open keypad
    // with its digits, a dialog, the Extras sub-page, the spectrum zoom)
    val curTab by rememberUpdatedState(tab)
    val curWide by rememberUpdatedState(wide)
    val content = remember {
        movableContentOf<Modifier> { m ->
            Column(m) {
                AppContent(curTab, curWide, lastExit, introOpen = intro, onTab = selectTab, onSettings = { showSettings = true }) { lastExit = null }
            }
        }
    }
    when (layout) {
        Layout.PHONE -> Scaffold(
            containerColor = Bg,
            topBar = {
                TopAppBar(
                    title = { AppTitle() },
                    actions = {
                        DeviceChip(device)
                        IconButton(onClick = { showSettings = true }) { Icon(Icons.Default.Settings, tr("Einstellungen")) }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = Bg),
                )
            },
            bottomBar = { BottomBar(tabs, tab, fn, selectTab) },
        ) { pad ->
            content(Modifier.fillMaxSize().padding(pad))
        }
        else -> Row(Modifier.fillMaxSize().background(Bg).windowInsetsPadding(WindowInsets.safeDrawing)) {
            val labels = layout == Layout.TABLET
            if (labels) {
                androidx.compose.material3.NavigationRail(
                    containerColor = Surface1,
                    header = {
                        IconButton(onClick = { showSettings = true }) { Icon(Icons.Default.Settings, tr("Einstellungen")) }
                    },
                ) {
                    Spacer(Modifier.weight(1f))
                    tabs.forEach { t ->
                        androidx.compose.material3.NavigationRailItem(
                            selected = tab == t.key,
                            onClick = { selectTab(t.key) },
                            icon = { TabIcon(t, fn) },
                            label = { Text(t.title, maxLines = 1, fontSize = 12.sp) },
                        )
                    }
                    Spacer(Modifier.weight(1f))
                }
            } else {
                CompactRail(tabs, tab, fn, device, onSettings = { showSettings = true }, onSelect = selectTab)
            }
            Column(Modifier.weight(1f).fillMaxHeight()) {
                if (labels) {
                    // tablets have room for the title bar as well
                    TopAppBar(
                        title = { AppTitle() },
                        actions = { DeviceChip(device) },
                        colors = TopAppBarDefaults.topAppBarColors(containerColor = Bg),
                        windowInsets = WindowInsets(0),
                    )
                }
                content(Modifier.weight(1f).fillMaxWidth())
            }
        }
    }
    if (showSettings) SettingsSheet(onIntro = { showSettings = false; intro = true }) { showSettings = false }
    if (intro) app.pocketspectra.ui.OnboardingDialog { intro = false; Radio.prefs.onboardingDone = true }
    else app.pocketspectra.ui.UpdateCheck(auto = true)
    app.pocketspectra.ui.AutoRecUpcomingDialog()
}

/** App name plus the SNR of the running function; on a narrow bar the name gives way first. */
@Composable
private fun AppTitle() {
    val snr by Radio.snr.collectAsState()
    // fixed layout: the name always the same size, the SNR always in its place ("–" without a
    // value), so nothing in the bar moves when a function starts, stops or the stick reconnects
    Row(verticalAlignment = Alignment.CenterVertically) {
        // shrinks rather than being cut where a theme's font is wider (Terminal)
        app.pocketspectra.ui.FitText(
            "Pocket Spectra", Modifier.weight(1f, fill = false),
            maxSize = app.pocketspectra.ui.Type.Large, minSize = 12.sp, fontWeight = FontWeight.Bold,
        )
        Box(Modifier.padding(start = 8.dp).widthIn(min = 92.dp)) {
            val v = snr
            if (v != null) app.pocketspectra.ui.SnrBadge(v)
            else Text(
                "SNR –", color = app.pocketspectra.ui.TextDim, fontSize = app.pocketspectra.ui.Type.Caption, fontWeight = FontWeight.Bold,
                maxLines = 1, softWrap = false, modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
            )
        }
    }
}

/** Tab icon with a small green dot when the tab's function is receiving. */
@Composable
private fun TabIcon(t: Tab, fn: Function) {
    Box {
        Icon(t.icon, t.title)
        if (fn in t.fns) Box(Modifier.size(8.dp).clip(CircleShape).background(Good).align(Alignment.TopEnd))
    }
}

/** Narrow side bar for phones held sideways: six tabs must fit into ~360 dp of height. */
@Composable
private fun CompactRail(tabs: List<Tab>, tab: String, fn: Function, device: DeviceState, onSettings: () -> Unit, onSelect: (String) -> Unit) {
    Surface(color = Surface1, modifier = Modifier.fillMaxHeight()) {
        Column(
            Modifier.width(64.dp).fillMaxHeight().verticalScroll(rememberScrollState()).padding(vertical = 4.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
        ) {
            IconButton(onClick = onSettings) { Icon(Icons.Default.Settings, tr("Einstellungen")) }
            // the stick's state as on the top bar of the other layouts: in words for TalkBack, and
            // the way to "Kein Stick" (search again, rtl_tcp servers)
            DeviceChip(device)
            Radio.snr.collectAsState().value?.let { app.pocketspectra.ui.SnrBadgeCompact(it) }
            tabs.forEach { t ->
                val sel = tab == t.key
                Box(
                    Modifier.size(width = 52.dp, height = 44.dp).clip(RoundedCornerShape(14.dp))
                        .background(if (sel) AccentDim else Color.Transparent)
                        .selectable(selected = sel, role = androidx.compose.ui.semantics.Role.Tab) { onSelect(t.key) },
                    contentAlignment = Alignment.Center,
                ) {
                    CompositionLocalProvider(LocalContentColor provides if (sel) TextMain else TextDim) { TabIcon(t, fn) }
                }
            }
        }
    }
}

/**
 * Bottom navigation for narrow screens. Own implementation instead of NavigationBar: with six
 * tabs the Material item (64 dp indicator) is wider than the space per tab on small phones,
 * which squeezed the icons and pushed labels off-centre.
 */
@Composable
private fun BottomBar(tabs: List<Tab>, tab: String, fn: Function, onSelect: (String) -> Unit) {
    Surface(color = Surface1) {
        Row(
            Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.navigationBars).height(68.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            tabs.forEach { t ->
                val sel = tab == t.key
                Column(
                    Modifier.weight(1f).fillMaxHeight()
                        .selectable(
                            selected = sel,
                            interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
                            indication = androidx.compose.material3.ripple(bounded = false, radius = 32.dp),
                            role = androidx.compose.ui.semantics.Role.Tab,
                        ) { onSelect(t.key) },
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Box(
                        Modifier.widthIn(min = 40.dp, max = 56.dp).fillMaxWidth(0.85f).height(30.dp).clip(RoundedCornerShape(15.dp))
                            .background(if (sel) AccentDim else Color.Transparent),
                        contentAlignment = Alignment.Center,
                    ) {
                        CompositionLocalProvider(LocalContentColor provides if (sel) TextMain else TextDim) { TabIcon(t, fn) }
                    }
                    app.pocketspectra.ui.FitText(
                        t.title,
                        Modifier.fillMaxWidth().padding(top = 3.dp, start = 2.dp, end = 2.dp),
                        maxSize = 12.sp,
                        color = if (sel) TextMain else TextDim,
                        fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Normal,
                    )
                }
            }
        }
    }
}

/** Content of the selected tab with the crash hint and the stick connection hint on top. */
@Composable
private fun androidx.compose.foundation.layout.ColumnScope.AppContent(tab: String, wide: Boolean, lastExit: String?, introOpen: Boolean, onTab: (String) -> Unit, onSettings: () -> Unit, onExitSeen: () -> Unit) {
    val device by Radio.device.collectAsState()
    // the hints stacked above the screen take at most 40 % of the window height and scroll:
    // in a short window (phone landscape, car display) the screen below keeps its room
    val maxHints = (androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp * 0.4f).dp
    val hintScroll = rememberScrollState()
    // scrollable only when the hints do not fit (else the screen below is the one that scrolls)
    Column(Modifier.fillMaxWidth().heightIn(max = maxHints).verticalScroll(hintScroll, enabled = hintScroll.maxValue > 0)) {
        if (lastExit != null) {
            Surface(color = Surface1, shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth().padding(16.dp)) {
                Column(Modifier.padding(16.dp)) {
                    Text(tr("{0} Der Fehlerbericht hilft, die Ursache zu finden.", lastExit), fontSize = 14.sp)
                    Row {
                        ReportButton(tr("Bericht teilen")) { onExitSeen() }
                        TextButton(onClick = { Diagnostics.markExitSeen(); onExitSeen() }, modifier = Modifier.padding(top = 8.dp)) {
                            Text(tr("Ausblenden"))
                        }
                    }
                }
            }
        }
        // the extras work without a stick: no connection hint there
        val source by Radio.source.collectAsState()
        if (tab != TAB_EXTRAS) when (val d = device) {
            is DeviceState.Connected -> {}
            DeviceState.NoDevice -> if (source.network) DeviceHint(
                if (source.host.isBlank()) tr("Netzwerk-Stick: rtl_tcp-Adresse in den Einstellungen eintragen.")
                else tr("Nicht mit dem rtl_tcp-Server {0} verbunden.", source.address),
                if (source.host.isBlank()) tr("Einstellungen") else tr("Verbinden"),
            ) { if (source.host.isBlank()) onSettings() else Radio.connect() }
            // no box over the screen: the chip "Kein Stick" at the top opens it (see DeviceChip);
            // the WLAN is still searched once per start for rtl_tcp servers
            else NoStickSearch(autoSearch = !introOpen)
            is DeviceState.Connecting -> DeviceHint(tr("Verbinde mit dem rtl_tcp-Server {0} …", d.target), tr("Abbrechen")) { Radio.stop() }
            DeviceState.WaitingForPermission -> DeviceHint(
                tr("Bitte erlaube den Zugriff auf den USB-Stick im Systemdialog."),
                tr("Zugriff anfragen"),
            ) { Radio.connect() }
            is DeviceState.Error -> DeviceHint(d.message, tr("Neu verbinden")) { Radio.connect() }
            is DeviceState.Reconnecting -> DeviceHint(
                if (d.attempt > 0) tr("{0} – verbinde automatisch neu (Versuch {1}) …", d.reason, d.attempt) else tr("{0} – verbinde automatisch neu …", d.reason),
                tr("Abbrechen"),
            ) { Radio.stop() }
        }
        // playing a recording instead of the stick
        val playback by Radio.playback.collectAsState()
        val progress by Radio.playbackProgress.collectAsState()
        playback?.let { p ->
            DeviceHint(tr("Wiedergabe der Aufnahme „{0}“ ({1} %) statt des Sticks.", p.title, (progress * 100).toInt()), tr("Beenden")) { Radio.stopPlayback() }
        }
        // network stick: warn when the WLAN cannot carry the data rate of the current function
        val link by Radio.netLink.collectAsState()
        link?.takeIf { it.slow && device is DeviceState.Connected }?.let {
            DeviceHint(
                String.format(
                    app.pocketspectra.i18n.I18n.locale,
                    tr("WLAN zu langsam: %.0f von %.0f Mbit/s. Näher an den Router oder Server per Kabel."),
                    it.mbit, it.neededMbit,
                ),
                tr("Einstellungen"),
            ) { onSettings() }
        }
    }
    // maps and the spectrum use the full width; text screens stay readable on tablets
    val digital by app.pocketspectra.ui.DigitalNav.mode.collectAsState()
    val shownDigital = if (tab.startsWith(TAB_FAV) && !tab.startsWith(TAB_FAV + "band:")) tab.removePrefix(TAB_FAV) else if (tab == TAB_DIGITAL) digital else null
    val bandTabs = if (tab.startsWith(TAB_FAV + "band:")) setOf(tab) else emptySet()
    val cfg = androidx.compose.ui.platform.LocalConfiguration.current
    val tall = app.pocketspectra.ui.tallTablet(cfg.screenWidthDp, cfg.screenHeightDp)
    val fullWidth = tall || shownDigital == "ADSB" || shownDigital == "APRS" || ((tab == TAB_ANALOG || tab in bandTabs) && wide) ||
        (shownDigital != null && app.pocketspectra.ui.digitalTwoPane(cfg.screenWidthDp, cfg.screenHeightDp, shownDigital))
    // the extras' lists and forms: wider on a laptop or tablet, still readable
    val maxWidth = if (tab == TAB_EXTRAS && cfg.screenWidthDp >= 900) 1100.dp else 760.dp
    // developer mode: the receiver's technical values, on every screen but the extras
    if (tab != TAB_EXTRAS) app.pocketspectra.ui.DevPanel()
    Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
        Box(if (fullWidth) Modifier.fillMaxSize() else Modifier.fillMaxHeight().widthIn(max = maxWidth).fillMaxWidth()) {
            when (tab) {
                TAB_ANALOG, in bandTabs -> app.pocketspectra.ui.AnalogScreen(wide)
                TAB_DIGITAL -> DigitalScreen()
                TAB_EXTRAS -> app.pocketspectra.ui.ExtrasScreen(onOpenRadio = { onTab(TAB_ANALOG) })
                else -> DigitalScreen(fixedId = tab.removePrefix(TAB_FAV))
            }
        }
    }
}

/** Small status chip in the top bar: stick connected / searching / error. */
@Composable
private fun DeviceChip(d: DeviceState) {
    val (text, color) = when (d) {
        is DeviceState.Connected -> tr("Stick bereit") to Good
        DeviceState.WaitingForPermission -> tr("Freigabe …") to Warn
        is DeviceState.Reconnecting, is DeviceState.Connecting -> tr("Verbinde …") to Warn
        else -> tr("Kein Stick") to Bad
    }
    val source by Radio.source.collectAsState()
    val noStick = d == DeviceState.NoDevice && !source.network
    var open by remember { mutableStateOf(false) }
    if (open && noStick) NoStickDialog { open = false }
    // one small icon of fixed size: USB or network, coloured by the state; the state in words for TalkBack
    IconButton(
        onClick = { if (noStick) open = true else Radio.connect() },
        modifier = Modifier.semantics { contentDescription = text },
    ) {
        Icon(if (source.network) Icons.Default.Wifi else Icons.Default.Usb, null, tint = color)
    }
}

/** No USB stick: the WLAN is searched once per start for rtl_tcp servers (not under the introduction). */
@Composable
private fun NoStickSearch(autoSearch: Boolean) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    if (autoSearch) LaunchedEffect(Unit) { app.pocketspectra.sdr.NetDiscovery.scanOnce(ctx, Radio.prefs.netPort) }
}

/**
 * Opened from the chip "Kein Stick": search for the USB stick again, or for an rtl_tcp server in
 * the WLAN. A found server is one tap away; nothing connects and the source setting does not
 * change without that tap.
 */
@Composable
private fun NoStickDialog(onDismiss: () -> Unit) {
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(tr("Kein Stick")) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(tr("Kein Stick gefunden. Per USB-OTG-Adapter anstecken."), fontSize = 15.sp)
                androidx.compose.material3.Button(onClick = { Radio.connect() }, modifier = Modifier.padding(top = 12.dp, bottom = 8.dp)) { Text(tr("Erneut suchen")) }
                app.pocketspectra.ui.ServerSearch(Radio.prefs.netPort) { s -> Radio.setSource(true, s.host, s.port); onDismiss() }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(tr("Schließen")) } },
    )
}
