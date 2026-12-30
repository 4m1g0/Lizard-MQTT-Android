package org.lizardapps.mqtt.ui

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import org.lizardapps.mqtt.LocalHub
import org.lizardapps.mqtt.Outgoing
import org.lizardapps.mqtt.R
import org.lizardapps.mqtt.TopicNode
import org.lizardapps.mqtt.validFilter
import org.lizardapps.mqtt.validTopic
import java.util.WeakHashMap

/** What the tree of a connection keeps while other things are shown. */
private class TreeState {
    val expanded = HashSet<String>()
    var changes by mutableIntStateOf(0)
    var query by mutableStateOf("")
    var order by mutableStateOf(TreeOrder.NAME)
    var paused by mutableStateOf<TopicNode?>(null)
    val cache = OrderCache()
    val list = LazyListState()

    fun expand(topics: Collection<String>, open: Boolean) {
        if (open) expanded += topics else expanded -= topics.toSet()
        changes++
    }
}

private val trees = WeakHashMap<UiState, HashMap<String, TreeState>>()

@Composable
fun TopicsPage() {
    val ui = LocalUi.current
    val id = ui.profileId ?: return
    key(id) { Tree(id, remember { trees.getOrPut(ui) { HashMap() }.getOrPut(id) { TreeState() } }) }
}

@Composable
private fun Tree(id: String, state: TreeState) {
    val hub = LocalHub.current
    val ui = LocalUi.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var rows by remember { mutableStateOf<List<TopicRow>>(emptyList()) }
    var deleting by remember { mutableStateOf<List<String>?>(null) }

    fun compute() {
        val root = state.paused ?: hub.session(id).root
        val hold = state.list.isScrollInProgress
        val next = flatRows(root, state.expanded, state.order, state.cache, hold, searchMatcher(state.query))
        // By activity the rows move: the view stays where it is instead of following the first one.
        if (state.order == TreeOrder.ACTIVITY && !hold) state.list.requestScrollToItem(state.list.firstVisibleItemIndex, state.list.firstVisibleItemScrollOffset)
        rows = next
    }
    // At most five times a second, however many messages arrive; what the user does is shown at once.
    LaunchedEffect(Unit) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { hub.version.collect { if (state.paused == null) compute(); delay(200) } }
    }
    LaunchedEffect(state.query, state.order, state.changes, state.paused) { compute() }

    Column(Modifier.fillMaxSize()) {
        Tools(id, state)
        if (state.paused != null) Text(stringResource(R.string.topics_paused), Modifier.padding(horizontal = 12.dp), color = Warn, style = MaterialTheme.typography.bodySmall)
        val searching = state.query.isNotEmpty()
        if (searching && state.query.any { it == '+' || it == '#' } && !validFilter(state.query))
            Text(stringResource(R.string.topics_bad_filter), Modifier.padding(horizontal = 12.dp), color = Bad, style = MaterialTheme.typography.bodySmall)
        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (rows.isEmpty()) EmptyState(stringResource(if (searching) R.string.topics_no_match else R.string.topics_empty))
            else LazyColumn(Modifier.fillMaxSize().testTag("topics"), state.list) {
                items(rows, key = { it.topic }) { row -> TopicLine(id, state, row, searching) { deleting = it } }
            }
        }
        TopicsSubscriptions(id)
    }

    val topics = deleting
    if (topics != null) {
        val scope = rememberCoroutineScope()
        val resources = LocalResources.current
        val listed = topics.take(100).joinToString("\n") + if (topics.size > 100) "\n… +${topics.size - 100}" else ""
        ConfirmDialog(
            stringResource(R.string.topics_delete_title), stringResource(R.string.topics_delete_text) + "\n\n" + listed,
            stringResource(R.string.topics_delete), true,
            {
                scope.attempt(ui) {
                    for (topic in topics) {
                        hub.publish(id, Outgoing(topic, ByteArray(0), 1, true))
                        hub.session(id).find(topic)?.retained = false          // the broker does not tell the subscribers that it was a retained one
                    }
                    state.changes++
                    ui.tell(resources.getQuantityString(R.plurals.topics_deleted, topics.size, topics.size))
                }
            },
            { deleting = null },
        )
    }
}

@Composable
private fun Tools(id: String, state: TreeState) {
    val hub = LocalHub.current
    var menu by remember { mutableStateOf(false) }
    var clearing by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(start = 8.dp, top = 2.dp, bottom = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(
            state.query, { state.query = it }, Modifier.weight(1f).testTag("search"), singleLine = true,
            placeholder = { Text(stringResource(R.string.topics_search), maxLines = 1) }, textStyle = TextStyle(fontFamily = FontFamily.Monospace),
            trailingIcon = if (state.query.isEmpty()) null else ({ SymbolButton("✕", stringResource(R.string.topics_clear_search), { state.query = "" }) }),
            keyboardOptions = KeyboardOptions(KeyboardCapitalization.None, autoCorrectEnabled = false),
        )
        val paused = state.paused != null
        SymbolButton(
            if (paused) "▷" else "‖", stringResource(if (paused) R.string.topics_resume else R.string.topics_pause),
            { state.paused = if (paused) null else snapshotTree(hub.session(id).root) }, color = if (paused) Warn else Dim,
        )
        Box {
            SymbolButton("⋮", stringResource(R.string.topics_menu), { menu = true })
            DropdownMenu(menu, { menu = false }) {
                @Composable
                fun item(text: Int, checked: Boolean = false, action: () -> Unit) =
                    DropdownMenuItem({ Text((if (checked) "✓ " else "") + stringResource(text)) }, { menu = false; action() })
                item(R.string.topics_by_name, state.order == TreeOrder.NAME) { state.order = TreeOrder.NAME }
                item(R.string.topics_by_activity, state.order == TreeOrder.ACTIVITY) { state.order = TreeOrder.ACTIVITY }
                HorizontalDivider(color = Line)
                item(R.string.topics_expand_all) { state.expand(branchTopics(state.paused ?: hub.session(id).root), true) }
                item(R.string.topics_collapse_all) { state.expanded.clear(); state.changes++ }
                HorizontalDivider(color = Line)
                item(R.string.topics_clear) { clearing = true }
            }
        }
    }
    if (clearing) ConfirmDialog(
        stringResource(R.string.topics_clear), stringResource(R.string.topics_clear_text), stringResource(R.string.topics_clear_confirm), true,
        { state.paused = null; hub.clear(id); state.changes++ }, { clearing = false },
    )
}

/** Deep levels stay readable on a narrow screen: the step shrinks after a few. */
private fun indent(depth: Int) = (if (depth <= 5) depth * 14 else minOf(70 + (depth - 5) * 4, 96)).dp

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TopicLine(id: String, state: TreeState, row: TopicRow, searching: Boolean, delete: (List<String>) -> Unit) {
    val hub = LocalHub.current
    val ui = LocalUi.current
    val context = LocalContext.current
    var menu by remember { mutableStateOf(false) }
    val flash = remember { Animatable(0f) }
    var seen by remember { mutableStateOf(row.total) }
    LaunchedEffect(row.total) {
        val arrived = row.total > seen
        seen = row.total
        if (arrived) { flash.snapTo(1f); flash.animateTo(0f, tween(700)) }
    }
    fun toggle() { if (row.branch && !searching) state.expand(listOf(row.topic), !row.open) }

    Row(
        Modifier.fillMaxWidth()
            .drawBehind { if (flash.value > 0f) drawRect(Accent, size = Size(3.dp.toPx(), size.height), alpha = flash.value) }
            .combinedClickable(onLongClick = { menu = true }) { if (row.count > 0) ui.open(Over.MessageView(row.topic)) else toggle() }
            .heightIn(min = 48.dp).testTag("topic:${row.topic}"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Spacer(Modifier.width(indent(row.depth) + 4.dp))
        val arrow = stringResource(if (row.open) R.string.topics_collapse else R.string.topics_expand, row.name)
        Box(
            Modifier.size(36.dp, 48.dp).then(if (row.branch) Modifier.clickable { toggle() }.semantics { contentDescription = arrow } else Modifier),
            Alignment.Center,
        ) { if (row.branch) Text(if (row.open) "▾" else "▸", color = Dim) }
        Column(Modifier.weight(1f).padding(vertical = 4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Box(Modifier.weight(1f)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        MonoText(row.name.ifEmpty { stringResource(R.string.topics_empty_level) }, Modifier.weight(1f, false), style = MaterialTheme.typography.bodyMedium, maxLines = 1)
                        if (row.retained) {
                            val retained = stringResource(R.string.topics_retained)
                            Text("R", Modifier.semantics { contentDescription = retained }, color = Warn, style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
                val counts = when {
                    row.branch -> stringResource(R.string.topics_branch_counts, row.topics, row.total)
                    row.count > 1 -> stringResource(R.string.topics_messages, row.count)
                    else -> ""
                }
                Text(counts, color = Dim, style = MaterialTheme.typography.labelSmall, maxLines = 1)
            }
            row.last?.let { m ->
                val text = remember(m) { m.payload.preview(120) }
                MonoText(text.ifEmpty { stringResource(R.string.topics_empty_payload) }, color = Dim, maxLines = 1)
            }
        }
        Box {
            SymbolButton("⋮", stringResource(R.string.topics_actions, row.topic), { menu = true }, color = Dim)
            DropdownMenu(menu, { menu = false }) {
                @Composable
                fun item(text: Int, action: () -> Unit) = DropdownMenuItem({ Text(stringResource(text)) }, { menu = false; action() })
                item(R.string.topics_copy) {
                    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("topic", row.topic))
                }
                if (validTopic(row.topic)) item(R.string.topics_publish_here) { ui.publish(Draft(row.topic)) }
                item(R.string.topics_log) { ui.logFilter = "${row.topic}/#"; ui.go(Page.LOG) }
                item(R.string.topics_rule) { ui.open(Over.RuleEditor(topic = if (row.count > 0) row.topic else "${row.topic}/#")) }
                val retained = if (menu) (state.paused ?: hub.session(id).root).let { root ->
                    row.topic.split("/").fold(root as TopicNode?) { n, name -> n?.children?.get(name) }?.let(::retainedTopics)
                }.orEmpty() else emptyList()
                if (retained.isNotEmpty()) item(R.string.topics_delete_retained) { delete(retained) }
            }
        }
    }
}
