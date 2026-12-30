package org.lizardapps.mqtt.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import org.lizardapps.mqtt.Link
import org.lizardapps.mqtt.LocalHub
import org.lizardapps.mqtt.R
import org.lizardapps.mqtt.Subscription
import org.lizardapps.mqtt.validFilter

/** A line under the tree that opens the list of subscriptions; nothing for a session file. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TopicsSubscriptions(id: String) {
    val hub = LocalHub.current
    val ui = LocalUi.current
    val scope = rememberCoroutineScope()
    val profiles by hub.profiles.collectAsState()
    val statuses by hub.status.collectAsState()
    var open by rememberSaveable { mutableStateOf(false) }
    val profile = profiles.firstOrNull { it.id == id } ?: return
    if (statuses[id]?.link == Link.OFFLINE) return
    val refused = statuses[id]?.refused.orEmpty()

    HorizontalDivider(color = Line)
    Row(Modifier.fillMaxWidth().clickable { open = true }.heightIn(min = 40.dp).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.topics_subscriptions, profile.subscriptions.size), Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
        if (refused.isNotEmpty()) Text(stringResource(R.string.topics_refused_count, refused.size), color = Bad, style = MaterialTheme.typography.labelLarge)
        Text("  ▴", color = Dim)
    }
    if (!open) return

    var topic by rememberSaveable { mutableStateOf("") }
    var qos by rememberSaveable { mutableIntStateOf(0) }
    ModalBottomSheet({ open = false }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 8.dp, bottom = 16.dp)) {
            profile.subscriptions.forEach { s ->
                Row(Modifier.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        MonoText(s.topic, style = MaterialTheme.typography.bodyMedium)
                        if (s.topic in refused) Text(stringResource(R.string.topics_refused), color = Bad, style = MaterialTheme.typography.bodySmall)
                    }
                    Text("QoS ${s.qos}", color = Dim, style = MaterialTheme.typography.labelMedium)
                    SymbolButton("✕", stringResource(R.string.topics_unsubscribe, s.topic), { scope.attempt(ui) { hub.unsubscribe(id, s.topic) } })
                }
            }
            val bad = topic.isNotEmpty() && !validFilter(topic)
            val repeated = profile.subscriptions.any { it.topic == topic }
            Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    topic, { topic = it }, Modifier.weight(1f).testTag("newFilter"), label = { Text(stringResource(R.string.topics_filter)) }, singleLine = true,
                    isError = bad || repeated, textStyle = TextStyle(fontFamily = FontFamily.Monospace),
                    supportingText = if (bad || repeated) ({ Text(stringResource(if (bad) R.string.topics_bad_filter else R.string.topics_repeated)) }) else null,
                    keyboardOptions = KeyboardOptions(KeyboardCapitalization.None, autoCorrectEnabled = false),
                )
                Choice("QoS", qos, listOf(0, 1, 2), { qos = it }, Modifier.width(76.dp).padding(start = 4.dp))
                TextButton(
                    { val s = Subscription(topic, qos); scope.attempt(ui) { hub.subscribe(id, s); topic = "" } },
                    enabled = topic.isNotEmpty() && !bad && !repeated,
                ) { Text(stringResource(R.string.topics_add)) }
            }
        }
    }
}
