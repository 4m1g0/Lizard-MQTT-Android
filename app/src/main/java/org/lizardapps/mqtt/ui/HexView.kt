package org.lizardapps.mqtt.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.lizardapps.mqtt.R

/** Above this the clipboard and the share sheet fail: Android passes them between processes. */
const val MAX_CLIP = 200_000

/** Returns false if it is too big to be copied. */
fun copyText(context: Context, text: String): Boolean {
    if (text.length > MAX_CLIP) return false
    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("MQTT", text))
    return true
}

private val HEX_STYLE = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp)
private const val OFFSET_CHARS = 8

private fun hexChars(perRow: Int) = perRow * 3 + if (perRow == 16) 1 else 0
private fun rowChars(perRow: Int) = OFFSET_CHARS + hexChars(perRow) + 1 + perRow

/** The byte of a row under a character position, in the hex or the text columns. */
private fun columnAt(position: Int, perRow: Int): Int? {
    val hex = position - OFFSET_CHARS
    if (hex < 0) return null
    if (hex < hexChars(perRow)) return (if (perRow == 16 && hex >= 25) hex - 1 else hex) / 3
    return (hex - hexChars(perRow) - 1).takeIf { it in 0 until perRow }
}

private fun hexRow(bytes: ByteArray, start: Int, perRow: Int, mark: (Int) -> Color?): AnnotatedString = buildAnnotatedString {
    pushStyle(SpanStyle(color = Dim))
    append(start.toString(16).padStart(6, '0') + "  ")
    pop()
    val end = minOf(bytes.size, start + perRow)
    fun marked(i: Int, text: String) {
        val colour = mark(i) ?: return run { append(text) }
        pushStyle(SpanStyle(background = colour))
        append(text)
        pop()
    }
    for (i in start until start + perRow) {
        if (perRow == 16 && i == start + 8) append(' ')
        if (i < end) { marked(i, hexString(bytes, from = i, to = i + 1)); append(' ') } else append("   ")
    }
    append(' ')
    for (i in start until end) marked(i, (bytes[i].toInt() and 0xFF).let { if (it in 32..126) it.toChar().toString() else "·" })
}

private val LIT = Color(0xFF4B3D8F)
private val PICKED = Color(0xFF7A5A14)
private val CHANGED = Color(0xFF5A2430)

/** The bytes around a range, which is lit: what is shown under the tree of fields. */
@Composable
fun HexStrip(bytes: ByteArray, start: Int, end: Int) {
    val rows = rowsOfRange(start, end, 8)
    // A long field: only its first rows.
    Column(Modifier.horizontalScroll(rememberScrollState()).testTag("hex-strip")) {
        for (row in maxOf(0, rows.first - 1)..minOf(rows.first + 3, rows.last + 1, maxOf(0, bytes.size - 1) / 8)) {
            Text(hexRow(bytes, row * 8, 8) { if (it >= start && it < end) LIT else null }, style = HEX_STYLE, softWrap = false)
        }
    }
}

/** A byte range that has to be scrolled to; a new one each time it is asked. */
class HexJump(val offset: Int)

/**
 * The bytes with their offsets. A tap selects one; a long press and drag, or "range" and a second tap, selects several.
 * [highlight] is the [start, end) of the chosen field. [onPick] is told of the byte tapped, and [picked] draws what the caller knows about it.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HexView(
    bytes: ByteArray, modifier: Modifier = Modifier, highlight: List<Int>? = null, changed: List<IntRange> = emptyList(), jump: HexJump? = null,
    onPick: (Int) -> Unit = {}, picked: @Composable () -> Unit = {},
) {
    val context = LocalContext.current
    val list = rememberLazyListState()
    var anchor by rememberSaveable { mutableStateOf(-1) }
    var last by rememberSaveable { mutableStateOf(-1) }
    var extending by rememberSaveable { mutableStateOf(false) }
    var tooBig by remember { mutableStateOf(false) }
    val from = minOf(anchor, last)
    val to = minOf(maxOf(anchor, last), bytes.size - 1)
    val selected = anchor >= 0 && from < bytes.size

    BoxWithConstraints(modifier.fillMaxSize()) {
        val density = LocalDensity.current
        val measurer = rememberTextMeasurer()
        val charPx = remember(density) { measurer.measure("0".repeat(100), HEX_STYLE).size.width / 100f }
        val padding = with(density) { 8.dp.toPx() }
        val widthPx = constraints.maxWidth - 2 * padding
        // 8 bytes are kept with a slightly smaller letter rather than going down to 4.
        val shrink = widthPx / (rowChars(8) * charPx)
        val perRow = if (rowChars(16) * charPx <= widthPx) 16 else if (shrink >= 0.8f) 8 else 4
        val style = if (perRow == 8 && shrink < 1) HEX_STYLE.copy(fontSize = HEX_STYLE.fontSize * (shrink * 0.98f)) else HEX_STYLE
        val cell = if (style === HEX_STYLE) charPx else charPx * shrink * 0.98f
        val rows = (bytes.size + perRow - 1) / perRow
        val tall = maxHeight
        val latest by rememberUpdatedState(bytes)

        LaunchedEffect(jump, perRow) {
            if (jump == null || jump.offset >= bytes.size) return@LaunchedEffect
            anchor = jump.offset
            last = jump.offset
            list.scrollToItem(maxOf(0, jump.offset / perRow - 1))
        }

        fun byteAt(x: Float, y: Float): Int? {
            val row = list.layoutInfo.visibleItemsInfo.firstOrNull { y >= it.offset && y < it.offset + it.size } ?: return null
            val column = columnAt(((x - padding) / cell).toInt(), perRow) ?: return null
            return (row.index * perRow + column).takeIf { it < latest.size }
        }

        Column(Modifier.fillMaxSize()) {
            if (bytes.isEmpty()) Text(stringResource(R.string.message_empty_payload), Modifier.weight(1f).padding(16.dp), color = Dim)
            else LazyColumn(
                Modifier.weight(1f).fillMaxWidth().testTag("hex")
                    .pointerInput(perRow, cell) {
                        detectTapGestures { at ->
                            val byte = byteAt(at.x, at.y) ?: return@detectTapGestures
                            if (extending && anchor >= 0) { last = byte; extending = false } else { anchor = byte; last = byte; onPick(byte) }
                        }
                    }
                    .pointerInput(perRow, cell) {
                        detectDragGesturesAfterLongPress(onDragStart = { at -> byteAt(at.x, at.y)?.let { anchor = it; last = it; onPick(it) } }) { change, _ ->
                            change.consume()
                            byteAt(change.position.x, change.position.y)?.let { last = it }
                        }
                    },
                list,
            ) {
                items(rows, key = { it }) { row ->
                    val text = hexRow(bytes, row * perRow, perRow) {
                        when {
                            selected && it in from..to -> PICKED
                            highlight != null && it >= highlight[0] && it < highlight[1] -> LIT
                            inRanges(changed, it) -> CHANGED
                            else -> null
                        }
                    }
                    Row(Modifier.fillMaxWidth().heightIn(min = 30.dp).padding(horizontal = 8.dp).testTag("hex-$row"),
                        verticalAlignment = Alignment.CenterVertically) {
                        Text(text, style = style, softWrap = false)
                    }
                }
            }
            if (!selected) return@Column
            HorizontalDivider(color = Line)
            Column(Modifier.heightIn(max = tall * 0.45f).verticalScroll(rememberScrollState()).padding(horizontal = 8.dp).testTag("inspector")) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    FlowRow(Modifier.weight(1f), itemVerticalAlignment = Alignment.CenterVertically) {
                        MonoText(
                            if (from == to) "@$from (0x${from.toString(16)})" else stringResource(R.string.message_selection, from, to, to - from + 1),
                            color = Accent,
                        )
                        TextButton({ extending = !extending }) { Text(stringResource(if (extending) R.string.message_tap_end else R.string.message_range)) }
                        TextButton({ tooBig = to - from >= MAX_CLIP || !copyText(context, hexString(bytes, from = from, to = to + 1)) }) {
                            Text(stringResource(R.string.message_copy_hex))
                        }
                        TextButton({ tooBig = to - from >= MAX_CLIP || !copyText(context, bytes.decodeToString(from, to + 1)) }) {
                            Text(stringResource(R.string.message_copy_text))
                        }
                    }
                    SymbolButton("✕", stringResource(R.string.message_close), { anchor = -1; extending = false })
                }
                if (tooBig) Text(stringResource(R.string.message_too_big), color = Warn)
                picked()
                for (value in inspect(bytes, from)) Row(Modifier.fillMaxWidth().padding(vertical = 1.dp)) {
                    MonoText(value.label, Modifier.weight(0.5f), color = Dim)
                    MonoText(if (value.be == null) value.le else "LE ${value.le}", Modifier.weight(1f).padding(end = 6.dp))
                    MonoText(value.be?.let { "BE $it" }.orEmpty(), Modifier.weight(1f))
                }
            }
        }
    }
}
