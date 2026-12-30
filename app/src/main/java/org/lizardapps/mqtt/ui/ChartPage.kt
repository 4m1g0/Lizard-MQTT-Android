package org.lizardapps.mqtt.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.lizardapps.mqtt.Hub
import org.lizardapps.mqtt.LocalHub
import org.lizardapps.mqtt.Problem
import org.lizardapps.mqtt.R
import java.util.WeakHashMap

/** Text given to the clipboard or to another application goes through a binder, which refuses big ones. */
private const val SHARE_LIMIT = 200_000
private const val CHUNK = 2000

private class SeriesData {
    var points = Points()
    var lastId = 0L
    var error by mutableStateOf<String?>(null)
}

private class Prepared(val samples: Samples, val line: Line2D, val stats: Stats?)

/** Kept while another page is shown, so that only what is new is asked for. */
private class ChartState {
    var range by mutableStateOf(0L)
    var fixed by mutableStateOf<Pair<Long, Long>?>(null)
    var split by mutableStateOf(false)
    var cursor by mutableStateOf<Long?>(null)
    var revision by mutableIntStateOf(0)
    val data = HashMap<Series, SeriesData>()
    var source: Any? = null

    suspend fun load(hub: Hub, chart: List<Series>) {
        val rules = hub.settings.value.rules to hub.schemas.value
        if (rules != source) { source = rules; data.clear(); revision++ }
        data.keys.retainAll(chart.toSet())
        for (series in chart) {
            val d = data.getOrPut(series) { SeriesData() }
            val messages = hub.session(series.profileId).messages
            val before = d.points.samples().size
            if (messages.isEmpty()) d.points = Points() else d.points.dropBefore(messages.first().id)
            if (before != d.points.samples().size) revision++
            val newest = messages.lastOrNull()?.id ?: continue
            if (newest <= d.lastId) continue
            val from = (d.lastId - messages.first().id + 1).coerceIn(0, messages.size.toLong()).toInt()
            // Copied now: the session changes while the values are extracted.
            val fresh = messages.subList(from, messages.size).filter { it.topic == series.topic }
            try {
                for (chunk in fresh.chunked(CHUNK)) {
                    val values = hub.extract(series.profileId, series.path, chunk)
                    chunk.forEachIndexed { i, m -> values[i]?.takeIf { it.isFinite() }?.let { d.points.add(m.id, m.time, it) } }
                    d.lastId = chunk.last().id
                    revision++
                }
                d.lastId = newest
                d.error = null
            } catch (e: Problem) {
                d.error = e.message
                revision++
            }
        }
    }

    companion object {
        private val states = WeakHashMap<UiState, ChartState>()
        fun of(ui: UiState) = states.getOrPut(ui) { ChartState() }
    }
}

@Composable
fun ChartPage() {
    val ui = LocalUi.current
    val hub = LocalHub.current
    val chart = ui.chart.toList()
    if (chart.isEmpty()) return EmptyState(stringResource(R.string.log_chart_empty))
    val state = remember(ui) { ChartState.of(ui) }
    val profiles by hub.profiles.collectAsState()
    var width by remember { mutableIntStateOf(1000) }
    var prepared by remember { mutableStateOf<Pair<Pair<Long, Long>?, Map<Series, Prepared>>>(null to emptyMap(), referentialEqualityPolicy()) }

    LaunchedEffect(chart) { while (true) { state.load(hub, chart); delay(1000) } }
    LaunchedEffect(chart) {
        snapshotFlow { listOf(state.revision, state.range, state.fixed, width) }.conflate().collect {
            // The views are taken here, in the main thread, and reduced elsewhere.
            val samples = chart.associateWith { s -> state.data[s]?.points?.samples() ?: Points().samples() }
            val window = state.fixed ?: followWindow(samples.values.toList(), state.range)
            val columns = width
            suspend fun reduce() = window to (window?.let { (a, b) ->
                samples.mapValues { (_, p) -> Prepared(p, decimate(p, a, b, columns), windowStats(p, a, b)) }
            } ?: emptyMap())
            prepared = if (samples.values.sumOf { it.size } > 5000) withContext(Dispatchers.Default) { reduce() } else reduce()
        }
    }

    val severalProfiles = chart.distinctBy { it.profileId }.size > 1
    val removed = stringResource(R.string.log_chart_removed_connection)
    val value = stringResource(R.string.log_chart_value)
    val names = chart.associateWith { s ->
        val connection = if (severalProfiles) (profiles.firstOrNull { it.id == s.profileId }?.name ?: removed) + " · " else ""
        "$connection${s.topic} · ${s.path.ifEmpty { value }}"
    }
    // A gesture moves the window before the lines are prepared again: they are drawn in the new one.
    val window = state.fixed ?: prepared.first
    val traces = chart.mapIndexedNotNull { i, s ->
        prepared.second[s]?.takeIf { it.samples.size > 0 }?.let { Trace(ChartColors[i % ChartColors.size], it.line) }
    }

    @Composable
    fun plots(modifier: Modifier) = Column(modifier.onSizeChanged { width = maxOf(1, it.width) }) {
        if (window == null || traces.isEmpty()) {
            Box(Modifier.fillMaxSize()) { EmptyState(stringResource(R.string.log_chart_no_values)) }
            return@Column
        }
        val gestures = Gestures(window, { a, b -> state.fixed = a to b }, { state.cursor = it }, { state.fixed = null; state.cursor = null })
        val groups = if (state.split) traces.map { listOf(it) } else listOf(traces)
        groups.forEachIndexed { i, group ->
            ChartPlot(group, gestures, state.cursor, i == groups.lastIndex, Modifier.fillMaxWidth().weight(1f).testTag("chart_plot"))
        }
    }

    @Composable
    fun table(modifier: Modifier) = LazyColumn(modifier.testTag("chart_table")) {
        items(chart, key = { it.toString() }) { series ->
            val p = prepared.second[series]
            val cursor = state.cursor
            Row(Modifier.fillMaxWidth().padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(12.dp).background(ChartColors[chart.indexOf(series) % ChartColors.size]))
                Column(Modifier.weight(1f).padding(horizontal = 8.dp, vertical = 2.dp)) {
                    MonoText(names.getValue(series), maxLines = 2)
                    val current = if (cursor == null) p?.samples?.let { if (it.size > 0) it.value(it.size - 1) else null } else p?.samples?.valueAt(cursor)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        MonoText(stringResource(if (cursor == null) R.string.log_chart_last else R.string.log_chart_at_cursor, formatValue(current)))
                        MonoText(stringResource(R.string.log_chart_min, formatValue(p?.stats?.min)), color = Dim)
                        MonoText(stringResource(R.string.log_chart_max, formatValue(p?.stats?.max)), color = Dim)
                        MonoText(stringResource(R.string.log_chart_mean, formatValue(p?.stats?.mean)), color = Dim)
                    }
                    state.data[series]?.error?.let { Text(it, color = Bad, style = MaterialTheme.typography.bodySmall) }
                }
                SymbolButton("✕", stringResource(R.string.log_chart_remove, names.getValue(series)), { ui.chart.remove(series) })
            }
            HorizontalDivider(color = Line)
        }
    }

    Column(Modifier.fillMaxSize()) {
        Controls(state, window) {
            val samples = chart.map { state.data[it]?.points?.samples() ?: Points().samples() }
            val titles = chart.map { names.getValue(it) }
            suspend { withContext(Dispatchers.Default) { toCsv(titles, samples) } }
        }
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val most = maxHeight * 0.4f
            if (maxWidth > maxHeight * 1.4f) Row {
                plots(Modifier.weight(1f).fillMaxHeight())
                table(Modifier.width(280.dp).fillMaxHeight())
            } else Column {
                plots(Modifier.weight(1f).fillMaxWidth())
                HorizontalDivider(color = Line)
                table(Modifier.fillMaxWidth().heightIn(max = most))
            }
        }
    }
}

private enum class CsvTarget { COPY, SHARE, SAVE }

/** [csv] takes the points of now, in the main thread, and gives what writes them. */
@Composable
private fun Controls(state: ChartState, window: Pair<Long, Long>?, csv: () -> suspend () -> String) {
    val hub = LocalHub.current
    val ui = LocalUi.current
    val context = LocalContext.current
    val scope = remember(ui) { PublishState.of(ui).scope }
    var menu by remember { mutableStateOf(false) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        if (uri != null) { val text = csv(); scope.attempt(ui) { hub.writeFile(uri, text().toByteArray()) } }
    }
    Row(Modifier.fillMaxWidth().padding(start = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), Arrangement.spacedBy(4.dp)) {
            listOf(60_000L to R.string.log_chart_minute, 600_000L to R.string.log_chart_ten_minutes, 0L to R.string.log_chart_all).forEach { (range, label) ->
                FilterChip(state.range == range && state.fixed == null, { state.range = range; state.fixed = null }, { Text(stringResource(label)) })
            }
            FilterChip(state.fixed == null, { state.fixed = if (state.fixed == null) window else null }, { Text(stringResource(R.string.log_chart_follow)) })
            FilterChip(state.split, { state.split = !state.split }, { Text(stringResource(R.string.log_chart_split)) })
        }
        Box {
            SymbolButton("⋮", stringResource(R.string.log_chart_csv), { menu = true })
            DropdownMenu(menu, { menu = false }) {
                listOf(CsvTarget.COPY to R.string.log_chart_copy, CsvTarget.SHARE to R.string.log_chart_share, CsvTarget.SAVE to R.string.log_chart_save)
                    .forEach { (target, label) ->
                        DropdownMenuItem({ Text(stringResource(label)) }, {
                            menu = false
                            if (target == CsvTarget.SAVE) save.launch("chart.csv")
                            else { val text = csv(); scope.launch { give(context, ui, target, text()) } }
                        })
                    }
            }
        }
    }
}

private fun give(context: Context, ui: UiState, target: CsvTarget, text: String) {
    if (text.length > SHARE_LIMIT) return ui.tell(context.getString(R.string.log_chart_too_big))
    if (target == CsvTarget.SHARE) {
        context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/csv").putExtra(Intent.EXTRA_TEXT, text), null))
    } else {
        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("CSV", text))
        ui.tell(context.getString(R.string.log_chart_copied, text.count { it == '\n' }))
    }
}
