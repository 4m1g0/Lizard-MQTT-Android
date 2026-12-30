package org.lizardapps.mqtt.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.lizardapps.mqtt.Field
import org.lizardapps.mqtt.R

/** A field that has to be opened up and scrolled into view; a new one each time it is asked. */
class Reveal(val path: String)

/** The decoded tree. Tapping a row selects it; tapping its arrow opens or closes it. */
@Composable
fun FieldTree(root: Field, modifier: Modifier = Modifier, selected: String? = null, reveal: Reveal? = null, onSelect: (Field) -> Unit = {}) {
    var toggled by rememberSaveable { mutableStateOf(HashMap<String, Boolean>()) }
    var filter by rememberSaveable { mutableStateOf("") }
    val list = rememberLazyListState()
    // Trees can have tens of thousands of fields: the rows are made outside the main thread.
    val rows by produceState(emptyList<FieldRow>(), root, toggled, filter) { value = withContext(Dispatchers.Default) { fieldRows(root, toggled, filter) } }

    var wanted by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(reveal) {
        if (reveal == null) return@LaunchedEffect
        filter = ""
        toggled = HashMap(toggled).apply { pathChain(root, reveal.path).dropLast(1).forEach { put(it.path, true) } }
        wanted = reveal.path
    }
    LaunchedEffect(wanted, rows) {
        val at = rows.indexOfFirst { it.node.path == wanted }
        if (at < 0) return@LaunchedEffect
        if (list.layoutInfo.visibleItemsInfo.none { it.index == at }) list.scrollToItem(at)
        wanted = null
    }

    Column(modifier.fillMaxSize()) {
        BasicTextField(
            filter, { filter = it }, Modifier.fillMaxWidth().padding(horizontal = 8.dp).testTag("field-filter"), singleLine = true,
            textStyle = MaterialTheme.typography.bodyMedium.copy(color = LocalContentColor.current), cursorBrush = SolidColor(Accent),
        ) { field ->
            Box(Modifier.heightIn(min = 40.dp).background(Raised, MaterialTheme.shapes.extraSmall).padding(horizontal = 12.dp), Alignment.CenterStart) {
                if (filter.isEmpty()) Text(stringResource(R.string.message_filter), color = Dim, style = MaterialTheme.typography.bodyMedium)
                field()
            }
        }
        if (rows.isEmpty() && filter.isNotEmpty()) Text(stringResource(R.string.message_no_field), Modifier.padding(16.dp), color = Dim)
        LazyColumn(Modifier.weight(1f).fillMaxWidth().testTag("fields"), list) {
            items(rows, key = { it.key }) { row -> FieldLine(row, row.node.path == selected,
                { toggled = HashMap(toggled).apply { put(row.node.path, !row.open) } }, onSelect) }
        }
    }
}

@Composable
private fun FieldLine(row: FieldRow, selected: Boolean, toggle: () -> Unit, onSelect: (Field) -> Unit) {
    val node = row.node
    Row(
        Modifier.fillMaxWidth().background(if (selected) Selected else Colors.surface).clickable { onSelect(node) }
            .heightIn(min = 40.dp).testTag("field-${node.path}"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Spacer(Modifier.width((minOf(row.depth, 10) * 12).dp))
        if (node.children.isNullOrEmpty()) Spacer(Modifier.width(32.dp)) else {
            val description = stringResource(if (row.open) R.string.message_collapse else R.string.message_expand)
            Box(Modifier.width(32.dp).height(40.dp).clickable(onClick = toggle).semantics { contentDescription = description }, Alignment.Center) {
                Text(if (row.open) "▾" else "▸", color = Dim)
            }
        }
        Column(Modifier.weight(1f).padding(end = 8.dp, top = 2.dp, bottom = 2.dp)) {
            val line = buildAnnotatedString {
                append(node.name)
                append("  ")
                val colour = when (node.kind) { "string" -> Good; "number", "boolean" -> Accent; "enum" -> Warn; else -> Dim }
                withStyle(SpanStyle(color = colour, fontFamily = FontFamily.Monospace)) { append(displayValue(node)) }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(line, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(
                    node.typeName, Modifier.padding(start = 8.dp).widthIn(max = 100.dp), color = Dim, style = MaterialTheme.typography.labelSmall,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            if (node.error != null) Text(node.error, color = Bad, style = MaterialTheme.typography.bodySmall)
        }
    }
}


