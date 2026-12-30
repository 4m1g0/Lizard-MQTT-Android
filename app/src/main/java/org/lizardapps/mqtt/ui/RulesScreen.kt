package org.lizardapps.mqtt.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import org.lizardapps.mqtt.LocalHub
import org.lizardapps.mqtt.R
import org.lizardapps.mqtt.Rule

/** The rules in their order. Every change here is saved at once. */
@Composable
fun RulesScreen() {
    val hub = LocalHub.current
    val ui = LocalUi.current
    val scope = rememberCoroutineScope()
    val settings by hub.settings.collectAsState()
    val schemas by hub.schemas.collectAsState()
    val info by hub.schemaInfo.collectAsState()
    var deleting by rememberSaveable { mutableStateOf<String?>(null) }
    val rules = settings.rules

    fun save(change: (List<Rule>) -> List<Rule>) = scope.attempt(ui) { hub.saveSettings(hub.settings.value.let { it.copy(rules = change(it.rules)) }) }
    fun move(id: String, by: Int) = save { all ->
        val i = all.indexOfFirst { it.id == id }
        if (i < 0 || i + by !in all.indices) all else all.toMutableList().apply { add(i + by, removeAt(i)) }
    }

    Column(Modifier.fillMaxSize()) {
        ScreenBar(stringResource(R.string.rules_title), { ui.back() }) {
            TextButton({ ui.open(Over.RuleEditor()) }) { Text(stringResource(R.string.rules_new)) }
        }
        if (rules.isEmpty()) return@Column EmptyState(stringResource(R.string.rules_empty))
        Text(stringResource(R.string.rules_hint), Modifier.padding(horizontal = 12.dp, vertical = 8.dp), color = Dim)
        LazyColumn(Modifier.weight(1f)) {
            itemsIndexed(rules, key = { _, r -> r.id }) { i, rule ->
                val name = rule.name.ifEmpty { stringResource(R.string.rules_unnamed) }
                var menu by remember { mutableStateOf(false) }
                Row(Modifier.fillMaxWidth().padding(start = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    val enable = stringResource(R.string.rules_enable, name)
                    Switch(rule.enabled, { on -> save { all -> all.map { if (it.id == rule.id) it.copy(enabled = on) else it } } },
                        Modifier.semantics { contentDescription = enable })
                    val edit = Modifier.weight(1f).clickable { ui.open(Over.RuleEditor(rule.id)) }.testTag("rule-${rule.id}")
                    Column(edit.heightIn(min = 56.dp).padding(start = 12.dp, top = 8.dp, bottom = 8.dp)) {
                        val warned = stepProblems(rule.step, schemas, info).isNotEmpty()
                        Text((if (warned) "⚠ " else "") + name, color = if (warned) Warn else Colors.onSurface)
                        MonoText(rule.topic, color = Dim, maxLines = 2)
                    }
                    Box {
                        SymbolButton("⋮", stringResource(R.string.rules_more, name), { menu = true })
                        DropdownMenu(menu, { menu = false }) {
                            DropdownMenuItem({ Text(stringResource(R.string.rules_up)) }, { menu = false; move(rule.id, -1) }, enabled = i > 0)
                            DropdownMenuItem({ Text(stringResource(R.string.rules_down)) }, { menu = false; move(rule.id, 1) }, enabled = i < rules.lastIndex)
                            DropdownMenuItem({ Text(stringResource(R.string.rules_delete), color = Bad) }, { menu = false; deleting = rule.id })
                        }
                    }
                }
                HorizontalDivider(color = Line)
            }
        }
    }
    val target = rules.firstOrNull { it.id == deleting } ?: return
    ConfirmDialog(
        stringResource(R.string.rules_delete_title), "${target.name}\n${target.topic}", stringResource(R.string.rules_delete), true,
        onConfirm = { save { all -> all.filter { it.id != target.id } } }, onDismiss = { deleting = null },
    )
}
