package org.lizardapps.mqtt.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import org.lizardapps.mqtt.Body
import org.lizardapps.mqtt.LocalHub
import org.lizardapps.mqtt.R
import org.lizardapps.mqtt.Template
import java.util.UUID

private enum class Ask { UPDATE, DELETE, RENAME }

/** Saved templates and the last messages sent. */
@Composable
fun PublishLibrary(state: PublishState, current: Body) {
    val hub = LocalHub.current
    val ui = LocalUi.current
    val settings by hub.settings.collectAsState()
    val templates = settings.templates
    var name by remember { mutableStateOf("") }
    var search by remember { mutableStateOf("") }
    var asked by remember { mutableStateOf<Pair<Ask, Template>?>(null) }
    fun save(next: List<Template>) { state.scope.attempt(ui) { hub.saveSettings(hub.settings.value.copy(templates = next)) } }
    fun template(id: String, name: String) = Template(id, name, state.topic.text, state.qos, state.retain, current, state.responseTopic.text)

    Section(stringResource(R.string.publish_templates)) {
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            OutlinedTextField(name, { name = it }, Modifier.weight(1f).testTag("publish_template_name"),
                label = { Text(stringResource(R.string.publish_template_name)) }, singleLine = true)
            OutlinedButton({ save(templates + template(UUID.randomUUID().toString(), name.trim())); name = "" },
                Modifier.heightIn(min = 48.dp).testTag("publish_template_save"), enabled = name.isNotBlank()) { Text(stringResource(R.string.publish_save)) }
        }
        if (templates.size > 5) OutlinedTextField(search, { search = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.publish_search)) }, singleLine = true)
        templates.filter { "${it.name} ${it.topic}".contains(search, ignoreCase = true) }.forEach { saved ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).clickable { state.load(saved.topic, saved.qos, saved.retain, saved.body, saved.responseTopic) }.heightIn(min = 48.dp),
                    Arrangement.Center) {
                    Text(saved.name)
                    MonoText(saved.topic, color = Dim, maxLines = 1)
                }
                var menu by remember(saved.id) { mutableStateOf(false) }
                Box {
                    SymbolButton("⋮", stringResource(R.string.publish_template_actions, saved.name), { menu = true })
                    DropdownMenu(menu, { menu = false }) {
                        listOf(Ask.UPDATE to R.string.publish_update, Ask.RENAME to R.string.publish_rename, Ask.DELETE to R.string.publish_delete).forEach { (ask, label) ->
                            DropdownMenuItem({ Text(stringResource(label)) }, { menu = false; asked = ask to saved })
                        }
                    }
                }
            }
        }
    }
    Section(stringResource(R.string.publish_history)) {
        Text(stringResource(R.string.publish_history_note), color = Dim)
        state.history.orEmpty().forEach { entry ->
            Column(Modifier.fillMaxWidth().clickable { state.load(entry.topic, entry.qos, entry.retain, entry.body, entry.responseTopic) }.heightIn(min = 48.dp),
                Arrangement.Center) {
                Text("${formatTime(entry.time).take(8)} · ${entry.connectionName} · ${formatName(entry.body.format)}", color = Dim)
                MonoText(entry.topic, maxLines = 2)
            }
        }
    }

    val (ask, saved) = asked ?: return
    val done = { asked = null }
    when (ask) {
        Ask.UPDATE -> ConfirmDialog(stringResource(R.string.publish_update_title), stringResource(R.string.publish_update_text, saved.name),
            stringResource(R.string.publish_update), false, { save(templates.map { if (it.id == saved.id) template(it.id, it.name) else it }) }, done)
        Ask.DELETE -> ConfirmDialog(stringResource(R.string.publish_delete_title), stringResource(R.string.publish_delete_text, saved.name),
            stringResource(R.string.publish_delete), true, { save(templates.filter { it.id != saved.id }) }, done)
        Ask.RENAME -> {
            var next by remember(saved.id) { mutableStateOf(saved.name) }
            AlertDialog(
                onDismissRequest = done,
                title = { Text(stringResource(R.string.publish_rename)) },
                text = { OutlinedTextField(next, { next = it }, label = { Text(stringResource(R.string.publish_template_name)) }, singleLine = true) },
                confirmButton = {
                    TextButton({ done(); save(templates.map { if (it.id == saved.id) it.copy(name = next.trim()) else it }) }, enabled = next.isNotBlank()) {
                        Text(stringResource(R.string.publish_rename))
                    }
                },
                dismissButton = { TextButton(done) { Text(stringResource(R.string.frame_cancel)) } },
            )
        }
    }
}
