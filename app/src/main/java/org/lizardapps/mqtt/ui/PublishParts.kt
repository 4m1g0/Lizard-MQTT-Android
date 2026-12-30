package org.lizardapps.mqtt.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import org.lizardapps.mqtt.LocalHub
import org.lizardapps.mqtt.R

@Composable
fun PublishProperties(state: PublishState) {
    Section(stringResource(R.string.publish_properties)) {
        val p = state.properties
        @Composable
        fun input(value: String, label: Int, change: (String) -> PropertyFields) =
            OutlinedTextField(value, { state.properties = change(it); state.problem = null }, Modifier.fillMaxWidth(), label = { Text(stringResource(label)) }, singleLine = true)
        input(p.contentType, R.string.publish_content_type) { p.copy(contentType = it) }
        input(p.responseTopic, R.string.publish_response_property) { p.copy(responseTopic = it) }
        input(p.correlationData, R.string.publish_correlation) { p.copy(correlationData = it) }
        input(p.expiry, R.string.publish_expiry) { p.copy(expiry = it) }
        p.userProperties.forEachIndexed { index, (name, value) ->
            fun set(pair: Pair<String, String>) { state.properties = p.copy(userProperties = p.userProperties.mapIndexed { i, old -> if (i == index) pair else old }) }
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
                OutlinedTextField(name, { set(it to value) }, Modifier.weight(1f), label = { Text(stringResource(R.string.publish_property_name)) }, singleLine = true)
                OutlinedTextField(value, { set(name to it) }, Modifier.weight(1f), label = { Text(stringResource(R.string.publish_property_value)) }, singleLine = true)
                SymbolButton("✕", stringResource(R.string.publish_property_remove), {
                    state.properties = p.copy(userProperties = p.userProperties.filterIndexed { i, _ -> i != index })
                })
            }
        }
        OutlinedButton({ state.properties = p.copy(userProperties = p.userProperties + ("" to "")) }, Modifier.heightIn(min = 48.dp)) {
            Text(stringResource(R.string.publish_property_add))
        }
    }
}

/** Repeated sends of every connection: they go on even if another one is shown. */
@Composable
fun PublishRepeats() {
    val hub = LocalHub.current
    val repeats by hub.repeats.collectAsState()
    val profiles by hub.profiles.collectAsState()
    if (repeats.isEmpty()) return
    Column(Modifier.fillMaxWidth().heightIn(max = 120.dp).verticalScroll(rememberScrollState()).padding(horizontal = 12.dp)) {
        repeats.forEach { repeat ->
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    MonoText(repeat.topic, maxLines = 1)
                    val name = profiles.firstOrNull { it.id == repeat.profileId }?.name ?: stringResource(R.string.publish_removed_connection)
                    val sent = if (repeat.count > 0) stringResource(R.string.publish_sent_of, repeat.sent, repeat.count) else stringResource(R.string.publish_sent_times, repeat.sent)
                    Text("$name · $sent · ${repeat.everyMs} ms", color = Dim, style = MaterialTheme.typography.bodySmall, maxLines = 2)
                    repeat.error?.let { Text(it, color = Bad, style = MaterialTheme.typography.bodySmall) }
                }
                OutlinedButton({ hub.stopRepeat(repeat.id) }, Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(if (repeat.error == null) R.string.publish_stop else R.string.publish_dismiss), color = if (repeat.error == null) Bad else Dim)
                }
            }
        }
    }
}
