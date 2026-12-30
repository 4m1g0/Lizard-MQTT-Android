package org.lizardapps.mqtt.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.lizardapps.mqtt.R
import java.nio.charset.CharacterCodingException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Title bar of the screens that open over the pages. */
@Composable
fun ScreenBar(title: String, onBack: () -> Unit, actions: @Composable RowScope.() -> Unit = {}) {
    Column {
        Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            SymbolButton("←", stringResource(R.string.frame_back), onBack)
            Text(title, Modifier.weight(1f).padding(horizontal = 4.dp), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            actions()
        }
        HorizontalDivider(color = Line)
    }
}

/** A 48 dp button that shows a character as its icon. */
@Composable
fun SymbolButton(symbol: String, description: String, onClick: () -> Unit, modifier: Modifier = Modifier, color: Color = Color.Unspecified, enabled: Boolean = true) {
    IconButton(onClick, modifier.semantics { contentDescription = description }, enabled = enabled) {
        Text(symbol, color = if (enabled) color else Dim, fontSize = 20.sp)
    }
}

@Composable
fun EmptyState(text: String, action: @Composable () -> Unit = {}) {
    Column(Modifier.fillMaxSize().padding(24.dp), Arrangement.spacedBy(12.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
        Text(text, color = Dim, textAlign = TextAlign.Center, modifier = Modifier.widthIn(max = 420.dp))
        action()
    }
}

@Composable
fun MonoText(
    text: String, modifier: Modifier = Modifier, color: Color = Color.Unspecified, style: TextStyle = MaterialTheme.typography.bodySmall,
    maxLines: Int = Int.MAX_VALUE,
) = Text(text, modifier, color, style = style.copy(fontFamily = FontFamily.Monospace), maxLines = maxLines, overflow = TextOverflow.Ellipsis)

@Composable
fun ConfirmDialog(title: String, text: String, confirm: String, danger: Boolean, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(text, Modifier.verticalScroll(rememberScrollState())) },
        confirmButton = { TextButton({ onDismiss(); onConfirm() }) { Text(confirm, color = if (danger) Bad else Accent) } },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.frame_cancel)) } },
    )
}

/** A compact exposed dropdown. [text] is how each option reads. */
@Composable
fun <T> Choice(label: String, value: T, options: List<T>, onChange: (T) -> Unit, modifier: Modifier = Modifier, text: @Composable (T) -> String = { it.toString() }) {
    var open by remember { mutableStateOf(false) }
    val shown = text(value)
    Box(modifier) {
        Surface(
            Modifier.heightIn(min = 48.dp).clickable { open = true }.semantics { stateDescription = shown },
            shape = MaterialTheme.shapes.extraSmall, border = BorderStroke(1.dp, Line), color = Color.Transparent,
        ) {
            Row(Modifier.padding(horizontal = 12.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f, false)) {
                    Text(label, style = MaterialTheme.typography.labelSmall, color = Dim)
                    Text(shown, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Text("▾", Modifier.padding(start = 8.dp), color = Dim)
            }
        }
        DropdownMenu(open, { open = false }) {
            options.forEach { option -> DropdownMenuItem({ Text(text(option), color = if (option == value) Accent else Color.Unspecified) }, { open = false; onChange(option) }) }
        }
    }
}

/** A collapsible block. It also opens when [startOpen] becomes true, to show what is wrong inside. */
@Composable
fun Section(title: String, startOpen: Boolean = false, content: @Composable ColumnScope.() -> Unit) {
    var open by rememberSaveable(title) { mutableStateOf(startOpen) }
    LaunchedEffect(startOpen) { if (startOpen) open = true }
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().clickable { open = !open }.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(if (open) "▾" else "▸", Modifier.padding(end = 8.dp), color = Dim)
            Text(title, style = MaterialTheme.typography.titleSmall)
        }
        if (open) Column(Modifier.fillMaxWidth().padding(bottom = 8.dp), Arrangement.spacedBy(8.dp), content = content)
        HorizontalDivider(color = Line)
    }
}

fun formatSize(bytes: Number): String {
    val n = bytes.toLong()
    return when {
        n < 1024 -> "$n B"
        n < 1024 * 1024 -> String.format(Locale.getDefault(), "%.1f kB", n / 1024.0)
        else -> String.format(Locale.getDefault(), "%.1f MB", n / (1024.0 * 1024))
    }
}

private val TIME = object : ThreadLocal<SimpleDateFormat>() {
    override fun initialValue() = SimpleDateFormat("HH:mm:ss.SSS", Locale.ROOT)
}

/** Local time of day, with milliseconds. */
fun formatTime(ms: Long): String = TIME.get()!!.format(Date(ms))

/** One line with the start of a payload: its text if it is printable UTF-8, otherwise hexadecimal pairs. [max] bytes are read at most. */
fun ByteArray.preview(max: Int): String {
    val end = minOf(size, max)
    var cut = end
    if (end < size) while (cut > 0 && end - cut < 3 && this[cut].toInt() and 0xC0 == 0x80) cut--      // not in the middle of a character
    val text = try { decodeToString(0, cut, true) } catch (_: CharacterCodingException) { null }
    val more = if (end < size) "…" else ""
    if (text != null && text.all { !it.isISOControl() || it == '\t' || it == '\r' || it == '\n' }) return text.replace(Regex("[\t\r\n]+"), " ") + more
    return joinToString(" ", limit = end, truncated = "…") { "%02x".format(it) }
}
