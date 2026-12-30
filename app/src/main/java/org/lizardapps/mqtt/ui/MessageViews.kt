package org.lizardapps.mqtt.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.withContext
import org.lizardapps.mqtt.Decoded
import org.lizardapps.mqtt.LocalHub
import org.lizardapps.mqtt.Message
import org.lizardapps.mqtt.Problem
import org.lizardapps.mqtt.R
import org.lizardapps.mqtt.Step

private const val TEXT_LIMIT = 256 * 1024

/** The decoded text, or the tree as JSON. */
@Composable
fun TextContent(decoded: Decoded) {
    var all by rememberSaveable { mutableStateOf(false) }
    class Parts(val chunks: List<String>, val length: Int)
    val parts by produceState<Parts?>(null, decoded, all) {
        value = withContext(Dispatchers.Default) {
            val text = decoded.text ?: decoded.root?.let { prettyJson(nodeToJson(it)) }.orEmpty()
            Parts(textChunks(if (all) text else text.take(TEXT_LIMIT)), text.length)
        }
    }
    val shown = parts ?: return
    Column(Modifier.fillMaxSize()) {
        SelectionContainer(Modifier.weight(1f)) {
            LazyColumn(Modifier.fillMaxSize().padding(horizontal = 8.dp).testTag("text")) {
                items(shown.chunks.size, key = { it }) { MonoText(shown.chunks[it].removeSuffix("\n")) }
            }
        }
        if (!all && shown.length > TEXT_LIMIT) Row(Modifier.padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.message_cut, formatSize(TEXT_LIMIT), formatSize(shown.length)), Modifier.weight(1f), color = Dim)
            TextButton({ all = true }) { Text(stringResource(R.string.message_show_all)) }
        }
    }
}

private class Difference(val bytes: ByteDiff?, val lines: List<DiffLine>, val byBytes: List<Int>)

private const val DIFF_BYTES = 16
private const val DIFF_RANGES = 2000

/** The bytes that changed, one line for each run of them. */
private fun byteLines(before: ByteArray, after: ByteArray, ranges: List<IntRange>): List<DiffLine> = ranges.take(DIFF_RANGES).map { r ->
    fun hex(b: ByteArray): String {
        val end = minOf(b.size, r.last + 1)
        if (r.first >= end) return "∅"
        return hexString(b, from = r.first, to = minOf(end, r.first + DIFF_BYTES)) + if (end - r.first > DIFF_BYTES) " …" else ""
    }
    DiffLine(if (r.first >= before.size) '+' else '~', "@${r.first}: ${hex(before)} → ${hex(after)}")
}

/** By path, by line or by byte, against [previous]. [onByte] is for the lines of bytes. */
@Composable
fun DiffContent(profileId: String, decoded: Decoded, previous: Message?, step: Step?, buffer: Int, onByte: (Int) -> Unit) {
    val hub = LocalHub.current
    val ui = LocalUi.current
    if (previous == null) return EmptyState(stringResource(R.string.message_no_previous))
    val diff by produceState<Difference?>(null, decoded, previous, step, buffer) {
        val before = try { hub.decode(profileId, previous, step) } catch (e: Problem) { return@produceState ui.tell(e.message!!) }
        value = withContext(Dispatchers.Default) {
            val old = before.buffers.getOrElse(buffer) { ByteArray(0) }
            val new = decoded.buffers.getOrElse(buffer) { ByteArray(0) }
            val bytes = diffBytes(old, new)
            val oldRoot = before.root
            val root = decoded.root
            val oldText = before.text
            val text = decoded.text
            when {
                oldRoot != null && root != null -> Difference(bytes, diffTrees(oldRoot, root), emptyList())
                oldText != null && text != null && decoded.format != "hex" -> Difference(bytes, aroundChanges(diffLines(oldText, text)), emptyList())
                else -> {
                    val cutOff = if (bytes.removed > 0) listOf(DiffLine('-', "@${new.size}…")) else emptyList()
                    Difference(bytes, byteLines(old, new, bytes.ranges) + cutOff, bytes.ranges.take(DIFF_RANGES).map { it.first })
                }
            }
        }
    }
    val shown = diff ?: return
    val bytes = shown.bytes ?: return
    Column(Modifier.fillMaxSize().padding(horizontal = 8.dp).testTag("diff")) {
        Text(
            if (bytes.same) stringResource(R.string.message_same) else stringResource(R.string.message_diff_bytes, bytes.changed, bytes.added, bytes.removed),
            Modifier.padding(vertical = 6.dp), color = Dim,
        )
        if (!bytes.same && shown.lines.isEmpty()) Text(stringResource(R.string.message_same_content))
        LazyColumn {
            itemsIndexed(shown.lines) { i, line ->
                val colour = when (line.type) { '+' -> Good; '-' -> Bad; '~' -> Warn; else -> Dim }
                val at = shown.byBytes.getOrNull(i)
                val modifier = if (at == null) Modifier else Modifier.clickable { onByte(at) }.heightIn(min = 40.dp)
                MonoText(
                    if (line.type == '.') line.text else "${line.type} ${line.text.take(500)}", modifier.fillMaxWidth().padding(vertical = 2.dp),
                    color = if (line.type == ' ') Color.Unspecified else colour,
                )
            }
        }
    }
}

/** The messages of the topic, the newest first. Only the rows on screen are decoded. */
@Composable
fun HistoryList(profileId: String, topic: String, current: Long?, onPick: (Long) -> Unit) {
    val hub = LocalHub.current
    val ui = LocalUi.current
    val version by hub.version.collectAsState()
    val settings by hub.settings.collectAsState()
    val info by hub.schemaInfo.collectAsState()
    val messages = remember(version, topic) { hub.session(profileId).messages.filter { it.topic == topic }.asReversed() }
    val latest by rememberUpdatedState(messages)
    val summaries = remember(topic, settings.rules, info) { mutableStateMapOf<Long, String>() }
    val list = rememberLazyListState()
    // New messages come in above: they are followed only from the top.
    SideEffect { if (list.firstVisibleItemIndex == 0 && list.firstVisibleItemScrollOffset == 0 && !list.isScrollInProgress) list.requestScrollToItem(0) }
    LaunchedEffect(summaries) {
        snapshotFlow { list.layoutInfo.visibleItemsInfo.mapNotNull { latest.getOrNull(it.index) }.filter { it.id !in summaries } }
            .distinctUntilChanged().conflate().collect { missing ->
                if (missing.isEmpty()) return@collect
                try { summaries.putAll(hub.summaries(profileId, missing)) } catch (e: Problem) { ui.tell(e.message!!) }
            }
    }
    LazyColumn(Modifier.fillMaxSize().testTag("history"), list) {
        items(messages, key = { it.id }) { m ->
            Column(
                Modifier.fillMaxWidth().background(if (m.id == current) Selected else Color.Transparent).clickable { onPick(m.id) }
                    .heightIn(min = 48.dp).padding(horizontal = 8.dp, vertical = 4.dp),
            ) {
                val flag = if (m.out) stringResource(R.string.message_sent) else if (m.retain) stringResource(R.string.message_retained) else ""
                Text("${formatTime(m.time)}  ${formatSize(m.payload.size)}  $flag", color = Dim, style = MaterialTheme.typography.labelSmall)
                MonoText(summaries[m.id].orEmpty(), maxLines = 1)
            }
        }
    }
}
