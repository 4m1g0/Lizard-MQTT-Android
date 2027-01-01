package org.lizardapps.mqtt.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.text.KeyboardOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.withContext
import org.lizardapps.mqtt.LocalHub
import org.lizardapps.mqtt.Message
import org.lizardapps.mqtt.Problem
import org.lizardapps.mqtt.R
import java.util.WeakHashMap

private const val BACKGROUND_FROM = 1000
private const val CACHE_LIMIT = 5000

private class LogShown(val rows: List<Message> = emptyList(), val bytes: Long = 0, val total: Int = 0)

/** Kept while another page is shown. */
private class LogState {
    var profileId: String? = null
    var filter by mutableStateOf(LogFilter())
    var paused by mutableStateOf<List<Message>?>(null)
    var follow by mutableStateOf(true)
    var open by mutableStateOf(false)
    var shown by mutableStateOf(LogShown(), referentialEqualityPolicy())
    var list = LazyListState()
    var log = FilteredLog(filter)
    val summaries = mutableStateMapOf<Long, String>()
    var summariesFor: Any? = null

    fun show(id: String) {
        if (id == profileId) return
        profileId = id
        paused = null
        follow = true
        shown = LogShown()
        log = FilteredLog(filter)
        list = LazyListState()
        summariesFor = null
        summaries.clear()
    }

    companion object {
        private val states = WeakHashMap<UiState, LogState>()
        fun of(ui: UiState) = states.getOrPut(ui) { LogState() }
    }
}

@Composable
fun LogPage() {
    val ui = LocalUi.current
    val id = ui.profileId ?: return EmptyState(stringResource(R.string.log_no_connection))
    val hub = LocalHub.current
    val state = remember(ui) { LogState.of(ui) }
    state.show(id)
    ui.logFilter?.let { taken ->
        LaunchedEffect(taken) {
            state.filter = state.filter.copy(topic = taken)
            state.open = true
            state.follow = true
            ui.logFilter = null
        }
    }

    LaunchedEffect(id, state.filter, state.paused) {
        if (state.log.filter != state.filter) state.log = FilteredLog(state.filter)
        val log = state.log
        hub.version.collect {
            val messages = state.paused ?: hub.session(id).messages
            val fresh = log.take(messages)
            val heavy = fresh.size > BACKGROUND_FROM || log.filter.text.isNotEmpty() && fresh.sumOf { it.payload.size } > 1_000_000
            val matched = if (heavy) withContext(Dispatchers.Default) { fresh.filter(log.filter::matches) } else fresh.filter(log.filter::matches)
            log.add(fresh, matched)
            state.shown = LogShown(log.rows.toList(), log.bytes, messages.size)
        }
    }
    val shown = state.shown

    Column(Modifier.fillMaxSize().imePadding()) {
        Filters(state)
        Toolbar(state, id, shown)
        HorizontalDivider(color = Line)
        if (shown.rows.isEmpty()) {
            EmptyState(stringResource(if (shown.total == 0) R.string.log_empty else R.string.log_no_match)) {
                if (shown.total > 0) Button({ state.filter = LogFilter() }, Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.log_clear_filters)) }
            }
        } else Rows(state, id, shown)
    }
}

@Composable
private fun Filters(state: LogState) {
    val filter = state.filter
    val active = filter != LogFilter()
    // Lying down the open filters would leave no room for the messages: they scroll.
    val tallest = (LocalConfiguration.current.screenHeightDp * 0.45f).dp
    Column(Modifier.fillMaxWidth().heightIn(max = tallest).verticalScroll(rememberScrollState()).padding(horizontal = 8.dp)) {
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            TextButton({ state.open = !state.open }, Modifier.weight(1f).heightIn(min = 48.dp).testTag("log_filters")) {
                Text(
                    (if (state.open) "▾ " else "▸ ") + stringResource(R.string.log_filters) +
                        if (active) " · " + listOf(filter.topic, filter.text).filter { it.isNotEmpty() }.joinToString(" · ").ifEmpty { "●" } else "",
                    Modifier.fillMaxWidth(), maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            if (active) SymbolButton("✕", stringResource(R.string.log_clear_filters), { state.filter = LogFilter() })
        }
        if (!state.open) return@Column
        val options = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false)
        val wrong = wrongTopicFilter(filter.topic)
        OutlinedTextField(filter.topic, { state.filter = filter.copy(topic = it) }, Modifier.fillMaxWidth().testTag("log_topic"),
            label = { Text(stringResource(R.string.log_topic_filter)) }, isError = wrong, singleLine = true, keyboardOptions = options,
            textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace))
        if (wrong) Text(stringResource(R.string.log_bad_filter), color = Bad, style = MaterialTheme.typography.bodySmall)
        OutlinedTextField(filter.text, { state.filter = filter.copy(text = it) }, Modifier.fillMaxWidth().testTag("log_text"),
            label = { Text(stringResource(R.string.log_payload_text)) }, singleLine = true, keyboardOptions = options)
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
            SizeField(filter.minSize, R.string.log_min_size, "log_min_size", Modifier.weight(1f)) { state.filter = filter.copy(minSize = it) }
            SizeField(filter.maxSize, R.string.log_max_size, "log_max_size", Modifier.weight(1f)) { state.filter = filter.copy(maxSize = it) }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(Direction.ALL to R.string.log_direction_all, Direction.IN to R.string.log_direction_in, Direction.OUT to R.string.log_direction_out)
                .forEach { (direction, label) -> FilterChip(filter.direction == direction, { state.filter = filter.copy(direction = direction) }, { Text(stringResource(label)) }) }
            FilterChip(filter.hideRetained, { state.filter = filter.copy(hideRetained = !filter.hideRetained) }, { Text(stringResource(R.string.log_hide_retained)) })
        }
    }
}

/** A limit of the size of the payload; empty = none. */
@Composable
private fun SizeField(value: Int?, label: Int, tag: String, modifier: Modifier, onChange: (Int?) -> Unit) {
    OutlinedTextField(value?.toString().orEmpty(), { text -> onChange(text.filter { it in '0'..'9' }.take(9).toIntOrNull()) }, modifier.testTag(tag),
        label = { Text(stringResource(label), maxLines = 1) }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
}

@Composable
private fun Toolbar(state: LogState, id: String, shown: LogShown) {
    val hub = LocalHub.current
    val ui = LocalUi.current
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { delay(1000); now = System.currentTimeMillis() } }
    var menu by remember { mutableStateOf(false) }
    var csv by remember { mutableStateOf(false) }
    var everything by remember { mutableStateOf(false) }
    val scope = remember(ui) { PublishState.of(ui).scope }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("*/*")) { uri ->
        if (uri != null) scope.attempt(ui) { hub.export(id, if (everything) hub.session(id).messages.toList() else state.shown.rows, uri, csv) }
    }
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), Arrangement.spacedBy(4.dp), Alignment.CenterVertically) {
        val count = shown.rows.size
        // Against the newest message while paused: the time goes on but the list does not.
        val perSecond = rate(shown.rows, if (state.paused == null) now else shown.rows.lastOrNull()?.time ?: now)
        Text(
            stringResource(R.string.log_statistics, count, "%.1f".format(perSecond), formatSize(shown.bytes)) +
                if (state.paused != null) " · " + stringResource(R.string.log_paused) else "",
            Modifier.weight(1f).testTag("log_statistics"), color = Dim, style = MaterialTheme.typography.bodySmall, maxLines = 2,
        )
        TextButton({ state.paused = if (state.paused == null) hub.session(id).messages.toList() else null }, Modifier.heightIn(min = 48.dp)) {
            Text(stringResource(if (state.paused == null) R.string.log_pause else R.string.log_resume))
        }
        Box {
            TextButton({ menu = true }, Modifier.heightIn(min = 48.dp), enabled = shown.total > 0) { Text(stringResource(R.string.log_export)) }
            DropdownMenu(menu, { menu = false }) {
                // With filters, the ones shown or everything in memory.
                val filtered = state.filter != LogFilter()
                (if (filtered) listOf(false, true) else listOf(false)).forEach { all ->
                    listOf("JSONL", "CSV").forEach { format ->
                        val label = if (!filtered) format
                        else stringResource(if (all) R.string.log_export_all else R.string.log_export_filtered, format)
                        DropdownMenuItem({ Text(label) }, { menu = false; everything = all; csv = format == "CSV"; save.launch("messages.${format.lowercase()}") },
                            enabled = all || count > 0)
                    }
                }
            }
        }
    }
}

@Composable
private fun Rows(state: LogState, id: String, shown: LogShown) {
    val hub = LocalHub.current
    val ui = LocalUi.current
    val list = state.list
    val rows = shown.rows

    LaunchedEffect(list) { list.interactionSource.interactions.collect { if (it is DragInteraction.Start) state.follow = false } }
    // Back at the end, by hand: follow again.
    LaunchedEffect(list) { snapshotFlow { list.isScrollInProgress }.collect { if (!it && !state.follow && !list.canScrollForward) state.follow = true } }
    LaunchedEffect(shown, state.follow) { if (state.follow && rows.isNotEmpty()) list.scrollToItem(rows.lastIndex) }

    val settings by hub.settings.collectAsState()
    val schemas by hub.schemas.collectAsState()
    val rules = settings.rules
    LaunchedEffect(list, id, rules, schemas) {
        // Only what was asked with other rules or schemas is thrown away, not at every visit of the page.
        val source = Triple(id, rules, schemas)
        if (state.summariesFor != source) { state.summaries.clear(); state.summariesFor = source }
        snapshotFlow { list.layoutInfo.visibleItemsInfo.map { it.key as Long } }.conflate().collect { keys ->
            val missing = keys.filter { it !in state.summaries }.mapNotNull { key -> state.shown.rows.let { r -> r.getOrNull(r.binarySearchBy(key) { it.id }) } }
            if (missing.isEmpty()) return@collect
            val found = try { hub.summaries(id, missing) } catch (e: Problem) { ui.tell(e.message!!); emptyMap() }
            if (state.summaries.size > CACHE_LIMIT) state.summaries.clear()
            // Those not answered are not asked again: the preview stays.
            missing.forEach { state.summaries[it.id] = found[it.id] ?: "" }
            delay(100)
        }
    }

    Box(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize().testTag("log_list"), list) {
            items(rows.size, { rows[it].id }) { index ->
                val m = rows[index]
                Column(Modifier.fillMaxWidth().clickable { ui.open(Over.MessageView(m.topic, m.id)) }.heightIn(min = 48.dp).padding(horizontal = 8.dp, vertical = 3.dp)) {
                    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
                        MonoText(formatTime(m.time), maxLines = 1)
                        MonoText(if (index > 0) formatDelta(m.time - rows[index - 1].time) else "", Modifier.weight(1f), Dim, maxLines = 1)
                        MonoText(stringResource(if (m.out) R.string.log_out else R.string.log_in), color = if (m.out) Warn else Good, maxLines = 1)
                        MonoText("q${m.qos}" + if (m.retain) " R" else "", color = Dim, maxLines = 1)
                        MonoText(formatSize(m.payload.size), color = Dim, maxLines = 1)
                    }
                    Text(
                        m.topic, style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace), color = Accent,
                        maxLines = 1, softWrap = false, overflow = TextOverflow.StartEllipsis,
                    )
                    MonoText(state.summaries[m.id]?.ifEmpty { null } ?: remember(m.id) { m.payload.preview(120) }, color = Dim, maxLines = 1)
                }
                HorizontalDivider(color = Line)
            }
        }
        if (!state.follow) Button({ state.follow = true }, Modifier.align(Alignment.BottomEnd).padding(12.dp).heightIn(min = 48.dp)) {
            Text(stringResource(R.string.log_follow))
        }
    }
}
