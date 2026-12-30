package org.lizardapps.mqtt.ui

import android.content.res.Configuration
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.merge
import org.lizardapps.mqtt.Hub
import org.lizardapps.mqtt.Link
import org.lizardapps.mqtt.LocalHub
import org.lizardapps.mqtt.Profile
import org.lizardapps.mqtt.R
import org.lizardapps.mqtt.Status

private val processUi = UiState()

@Composable
fun MainScreen(hub: Hub, ui: UiState = processUi) {
    MaterialTheme(Colors) {
        CompositionLocalProvider(LocalHub provides hub, LocalUi provides ui) {
            Surface(Modifier.fillMaxSize(), color = Colors.surface) { Frame() }
        }
    }
}

@Composable
private fun Frame() {
    val hub = LocalHub.current
    val ui = LocalUi.current
    val profiles by hub.profiles.collectAsState()
    val pages = rememberSaveableStateHolder()
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(profiles, ui.profileId) {
        if (profiles.none { it.id == ui.profileId })
            ui.profileId = (profiles.firstOrNull { hub.status.value[it.id]?.link == Link.CONNECTED } ?: profiles.firstOrNull())?.id
    }
    LaunchedEffect(hub, ui) { merge(ui.snacks, hub.notices).collectLatest { snackbar.showSnackbar(it) } }
    // Before the screens on top: theirs, registered later, take precedence.
    BackHandler(ui.over.isNotEmpty()) { ui.back() }

    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding()) {
        val rail = landscape || maxWidth >= 600.dp
        val pane = (ui.over.singleOrNull() as? Over.MessageView).takeIf { maxWidth >= 840.dp && ui.page == Page.TOPICS && profiles.isNotEmpty() }
        KeepStates(pages)
        if (ui.over.isEmpty() || pane != null) {
            if (profiles.isEmpty()) Welcome() else Home(profiles, pages, rail, pane)
        } else {
            val screen = ui.over.last()
            pages.SaveableStateProvider("${ui.over.size} $screen") { OverScreen(screen) }
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
    }
    val statuses by hub.status.collectAsState()
    profiles.firstOrNull { statuses[it.id]?.certificate != null }?.let { CertificateDialog(it, statuses.getValue(it.id).certificate!!) }
}

/** Forgets the state of the screens that were closed, so that they open afresh. */
@Composable
private fun KeepStates(holder: SaveableStateHolder) {
    val ui = LocalUi.current
    val known = remember { HashSet<String>() }
    val open = ui.over.mapIndexed { i, screen -> "${i + 1} $screen" }
    SideEffect {
        known.filter { it !in open }.forEach { holder.removeState(it); known -= it }
        known += open
    }
}

@Composable
private fun OverScreen(screen: Over) = when (screen) {
    is Over.MessageView -> MessageScreen(screen)
    is Over.ConnectionEditor -> ConnectionEditorScreen(screen.profileId)
    is Over.RuleEditor -> RuleEditorScreen(screen)
    Over.Schemas -> SchemasScreen()
    Over.Rules -> RulesScreen()
    Over.Options -> OptionsScreen()
}

private fun Page.label() = when (this) {
    Page.TOPICS -> R.string.frame_topics
    Page.LOG -> R.string.frame_log
    Page.CHART -> R.string.frame_chart
    Page.PUBLISH -> R.string.frame_publish
}

private fun Page.icon() = when (this) {
    Page.TOPICS -> R.drawable.ic_frame_topics
    Page.LOG -> R.drawable.ic_frame_log
    Page.CHART -> R.drawable.ic_frame_chart
    Page.PUBLISH -> R.drawable.ic_frame_publish
}

@Composable
private fun Home(profiles: List<Profile>, pages: SaveableStateHolder, rail: Boolean, pane: Over.MessageView?) {
    val ui = LocalUi.current
    val profile = profiles.firstOrNull { it.id == ui.profileId }
    val statuses by LocalHub.current.status.collectAsState()
    val keyboard = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    Scaffold(
        topBar = { TopBar(profiles, profile, statuses) },
        bottomBar = {
            if (!rail && !keyboard) NavigationBar {
                Page.entries.forEach { page ->
                    NavigationBarItem(
                        ui.page == page, { ui.go(page) }, { Icon(painterResource(page.icon()), null, Modifier.size(24.dp)) }, Modifier.testTag("page-$page"),
                        label = { Text(stringResource(page.label()), maxLines = 1) },
                    )
                }
            }
        },
        containerColor = Color.Transparent, contentWindowInsets = WindowInsets(0, 0, 0, 0),
    ) { padding ->
        Row(Modifier.padding(padding).consumeWindowInsets(padding).fillMaxSize()) {
            if (rail) NavigationRail(Modifier.verticalScroll(rememberScrollState()), windowInsets = WindowInsets(0, 0, 0, 0)) {
                Page.entries.forEach { page ->
                    NavigationRailItem(
                        ui.page == page, { ui.go(page) }, { Icon(painterResource(page.icon()), null, Modifier.size(24.dp)) }, Modifier.testTag("page-$page"),
                        label = { Text(stringResource(page.label()), maxLines = 1) },
                    )
                }
            }
            Column(Modifier.weight(1f).fillMaxHeight()) {
                ErrorStrip(statuses[profile?.id]?.error)
                Row(Modifier.weight(1f)) {
                    Box(Modifier.weight(1f).fillMaxHeight()) {
                        pages.SaveableStateProvider("page ${ui.page}") {
                            when (ui.page) {
                                Page.TOPICS -> TopicsPage()
                                Page.LOG -> LogPage()
                                Page.CHART -> ChartPage()
                                Page.PUBLISH -> PublishPage()
                            }
                        }
                    }
                    if (pane != null) {
                        VerticalDivider(color = Line)
                        Box(Modifier.weight(1.2f).fillMaxHeight()) { key(ui.profileId) { MessageScreen(pane) } }
                    }
                }
            }
        }
    }
}

private fun Link.color() = when (this) {
    Link.CONNECTED -> Good
    Link.CONNECTING, Link.RECONNECTING -> Warn
    Link.DISCONNECTED, Link.OFFLINE -> Dim
}

private fun Link.label() = when (this) {
    Link.DISCONNECTED -> R.string.frame_disconnected
    Link.CONNECTING -> R.string.frame_connecting
    Link.CONNECTED -> R.string.frame_connected
    Link.RECONNECTING -> R.string.frame_reconnecting
    Link.OFFLINE -> R.string.frame_offline
}

/** Connect or disconnect, according to the state; nothing for a session file. */
@Composable
private fun LinkButton(id: String, link: Link) {
    val hub = LocalHub.current
    val ui = LocalUi.current
    val scope = rememberCoroutineScope()
    if (link == Link.OFFLINE) return
    val connect = link == Link.DISCONNECTED
    TextButton({ scope.attempt(ui) { if (connect) hub.connect(id) else hub.disconnect(id) } }) {
        Text(stringResource(if (connect) R.string.frame_connect else R.string.frame_disconnect), maxLines = 1)
    }
}

@Composable
private fun TopBar(profiles: List<Profile>, profile: Profile?, statuses: Map<String, Status>) {
    val ui = LocalUi.current
    var sheet by rememberSaveable { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    val link = statuses[profile?.id]?.link ?: Link.DISCONNECTED
    Column {
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 12.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Image(painterResource(R.drawable.ic_frame_logo), null, Modifier.size(32.dp))
            Column(Modifier.weight(1f).clickable { sheet = true }.heightIn(min = 48.dp).padding(horizontal = 10.dp).testTag("connections"), Arrangement.Center) {
                Text((profile?.name ?: "") + "  ▾", style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("● " + stringResource(link.label()), style = MaterialTheme.typography.labelMedium, color = link.color(), maxLines = 1)
            }
            if (profile != null) LinkButton(profile.id, link)
            Box {
                SymbolButton("⋮", stringResource(R.string.frame_menu), { menu = true })
                DropdownMenu(menu, { menu = false }) {
                    listOf(R.string.frame_rules to Over.Rules, R.string.frame_schemas to Over.Schemas, R.string.frame_options to Over.Options).forEach { (text, screen) ->
                        DropdownMenuItem({ Text(stringResource(text)) }, { menu = false; ui.open(screen) })
                    }
                }
            }
        }
        HorizontalDivider(color = Line)
    }
    if (sheet) Connections(profiles, statuses) { sheet = false }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Connections(profiles: List<Profile>, statuses: Map<String, Status>, close: () -> Unit) {
    val hub = LocalHub.current
    val ui = LocalUi.current
    val scope = rememberCoroutineScope()
    var removing by remember { mutableStateOf<Profile?>(null) }
    ModalBottomSheet(close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        LazyColumn(Modifier.fillMaxWidth()) {
            items(profiles, key = { it.id }) { p ->
                val link = statuses[p.id]?.link ?: Link.DISCONNECTED
                Row(
                    Modifier.fillMaxWidth().clickable { ui.profileId = p.id; close() }.heightIn(min = 56.dp).padding(start = 16.dp, end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("●", color = link.color())
                    Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                        Text(p.name, color = if (p.id == ui.profileId) Accent else Color.Unspecified, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        MonoText(if (link == Link.OFFLINE) stringResource(R.string.frame_offline) else "${p.host}:${p.port}", color = Dim, maxLines = 1)
                    }
                    LinkButton(p.id, link)
                    if (link == Link.OFFLINE) SymbolButton("✕", stringResource(R.string.frame_remove_named, p.name), { removing = p })
                    else SymbolButton("✎", stringResource(R.string.frame_edit_named, p.name), { close(); ui.open(Over.ConnectionEditor(p.id)) })
                }
            }
            item {
                TextButton({ close(); ui.open(Over.ConnectionEditor(null)) }, Modifier.padding(8.dp).heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.frame_add_connection))
                }
            }
        }
    }
    removing?.let { p ->
        ConfirmDialog(
            stringResource(R.string.frame_delete_title), stringResource(R.string.frame_delete_text, p.name), stringResource(R.string.frame_delete), true,
            { scope.attempt(ui) { hub.removeProfile(p.id) } }, { removing = null },
        )
    }
}

@Composable
private fun ErrorStrip(error: String?) {
    if (error == null) return
    var open by rememberSaveable(error) { mutableStateOf(false) }
    Text(
        error, Modifier.fillMaxWidth().clickable { open = !open }.heightIn(min = 32.dp).padding(horizontal = 12.dp, vertical = 6.dp).testTag("error"),
        color = Bad, style = MaterialTheme.typography.bodySmall, maxLines = if (open) Int.MAX_VALUE else 1, overflow = TextOverflow.Ellipsis,
    )
    HorizontalDivider(color = Line)
}

@Composable
private fun Welcome() {
    val ui = LocalUi.current
    val import = rememberImportConnections()
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        Arrangement.spacedBy(12.dp, Alignment.CenterVertically), Alignment.CenterHorizontally,
    ) {
        Image(painterResource(R.drawable.ic_frame_logo), null, Modifier.size(96.dp))
        Text(stringResource(R.string.app_name), style = MaterialTheme.typography.headlineSmall)
        Text(stringResource(R.string.frame_welcome), Modifier.widthIn(max = 420.dp), textAlign = TextAlign.Center)
        Button({ ui.open(Over.ConnectionEditor(null)) }, Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.frame_add_connection)) }
        OutlinedButton(import, Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.frame_import)) }
        Text(
            stringResource(R.string.frame_import_hint), Modifier.widthIn(max = 420.dp), color = Dim, style = MaterialTheme.typography.bodySmall,
            textAlign = TextAlign.Center,
        )
        TextButton({ ui.open(Over.Options) }) { Text(stringResource(R.string.frame_options)) }
    }
}
