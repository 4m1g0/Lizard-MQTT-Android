package org.lizardapps.mqtt.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.serialization.json.Json
import org.lizardapps.mqtt.Decoded
import org.lizardapps.mqtt.Hub
import org.lizardapps.mqtt.LocalHub
import org.lizardapps.mqtt.Message
import org.lizardapps.mqtt.Problem
import org.lizardapps.mqtt.R
import org.lizardapps.mqtt.Rule
import org.lizardapps.mqtt.Step
import org.lizardapps.mqtt.topicMatches
import org.lizardapps.mqtt.validFilter

private fun sessionsOf(hub: Hub, connectionId: String?) = hub.profiles.value.map { it.id }.filter { connectionId == null || it == connectionId }

/** The newest message in memory that the rule would take, with its connection. */
private fun lastMatching(hub: Hub, rule: Rule): Pair<String, Message>? =
    sessionsOf(hub, rule.connectionId).mapNotNull { id -> hub.session(id).messages.lastOrNull { topicMatches(rule.topic, it.topic) }?.let { id to it } }
        .maxByOrNull { it.second.time }

@Composable
fun RuleEditorScreen(editor: Over.RuleEditor) {
    val hub = LocalHub.current
    val ui = LocalUi.current
    val scope = rememberCoroutineScope()
    val profiles by hub.profiles.collectAsState()
    val schemas by hub.schemas.collectAsState()
    val info by hub.schemaInfo.collectAsState()

    // What is compared with to know if something would be lost, and what is being edited. Both as JSON, to survive a rotation.
    val original = rememberSaveable(editor) {
        val saved = hub.settings.value.rules.firstOrNull { it.id == editor.ruleId }
        Json.encodeToString(Rule.serializer(), saved ?: newRule(editor.topic))
    }
    var text by rememberSaveable(editor) {
        var rule = Json.decodeFromString(Rule.serializer(), original)
        // A step given to a rule that exists is not applied: what it has is what is edited.
        editor.step?.takeIf { rule.id != editor.ruleId }?.let { rule = rule.copy(transforms = it.transforms, decoder = it.decoder, nested = it.nested) }
        editor.nestedPath?.let { rule = rule.withNested(it) }
        mutableStateOf(Json.encodeToString(Rule.serializer(), rule))
    }
    val rule = remember(text) { Json.decodeFromString(Rule.serializer(), text) }
    fun update(next: Rule) { text = Json.encodeToString(Rule.serializer(), next) }

    var leaving by rememberSaveable { mutableStateOf(false) }
    val changed = text != original
    fun leave() { if (changed) leaving = true else ui.back() }
    BackHandler(changed) { leaving = true }
    val problem = saveProblem(rule)

    Column(Modifier.fillMaxSize().imePadding()) {
        ScreenBar(stringResource(if (editor.ruleId == null) R.string.rules_new else R.string.rules_edit), ::leave) {
            TextButton({
                scope.attempt(ui) {
                    hub.saveSettings(hub.settings.value.let { it.copy(rules = withRule(it.rules, rule.copy(name = rule.name.ifBlank { rule.topic }))) })
                    ui.back()
                }
            }, enabled = problem == null) { Text(stringResource(R.string.rules_save)) }
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 12.dp).testTag("editor"), Arrangement.spacedBy(8.dp)) {
            val warnings = (listOfNotNull(problem) + stepProblems(rule.step, schemas, info)).distinct()
            for (w in warnings) Text("⚠ " + stringResource(w.text, *w.args.toTypedArray()), color = Warn, style = MaterialTheme.typography.bodySmall)
            OutlinedTextField(
                rule.name, { update(rule.copy(name = it)) }, Modifier.fillMaxWidth().testTag("rule-name"), singleLine = true,
                label = { Text(stringResource(R.string.rules_name)) },
            )
            val matches by produceState<Int?>(null, rule.topic, rule.connectionId) {
                delay(200)
                value = matchingTopics(sessionsOf(hub, rule.connectionId).map(hub::session), rule.topic)
            }
            OutlinedTextField(
                rule.topic, { update(rule.copy(topic = it.replace("\n", ""))) }, Modifier.fillMaxWidth().testTag("rule-topic"),
                textStyle = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Monospace),
                isError = !validFilter(rule.topic), label = { Text(stringResource(R.string.rules_topic)) },
                supportingText = {
                    val seen = matches
                    Text(if (!validFilter(rule.topic)) stringResource(R.string.rules_bad_filter) else seen?.let { stringResource(R.string.rules_matches,
                        it) }.orEmpty())
                },
            )
            val all = stringResource(R.string.rules_all_connections)
            Choice(
                stringResource(R.string.rules_connection), rule.connectionId, listOf<String?>(null) + profiles.map { it.id },
                { update(rule.copy(connectionId = it)) }, Modifier.fillMaxWidth(),
            ) { id -> if (id == null) all else profiles.firstOrNull { it.id == id }?.let { it.name.ifEmpty { it.host } } ?: id }
            StepEditor(rule.step) { update(rule.copy(transforms = it.transforms, decoder = it.decoder, nested = it.nested)) }
            HorizontalDivider(color = Line)
            Preview(rule)
        }
    }
    if (leaving) ConfirmDialog(
        stringResource(R.string.rules_discard_title), stringResource(R.string.rules_discard_text), stringResource(R.string.rules_discard), true,
        onConfirm = { ui.back() }, onDismiss = { leaving = false },
    )
}

/** What the rule makes of the last message it would take. */
@Composable
private fun Preview(rule: Rule) {
    val hub = LocalHub.current
    class Result(val message: Message?, val decoded: Decoded? = null, val error: String? = null)
    var again by remember { mutableStateOf(0) }
    var result by remember { mutableStateOf<Result?>(null) }
    val step: Step = rule.step
    LaunchedEffect(rule.topic, rule.connectionId, step, again, hub.schemaInfo.collectAsState().value) {
        delay(400)
        val found = if (validFilter(rule.topic)) lastMatching(hub, rule) else null
        result = if (found == null) Result(null) else try {
            Result(found.second, hub.decode(found.first, found.second, step))
        } catch (e: Problem) {
            Result(found.second, error = e.message)
        }
    }
    Column(Modifier.fillMaxWidth().padding(bottom = 12.dp).testTag("preview")) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.rules_preview), Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
            TextButton({ again++ }) { Text(stringResource(R.string.rules_latest)) }
        }
        val shown = result ?: return@Column
        val message = shown.message ?: return@Column Text(stringResource(R.string.rules_no_match), color = Dim)
        MonoText("${message.topic}  ${formatTime(message.time)}", color = Dim, maxLines = 2)
        shown.error?.let { Text(it, color = Bad) }
        val decoded = shown.decoded ?: return@Column
        if (!decoded.ok) Text(decoded.error.orEmpty(), color = Bad)
        val root = decoded.root
        if (root != null) FieldTree(root, Modifier.height(280.dp))
        else MonoText(decoded.text?.take(2000) ?: decoded.buffers.getOrNull(decoded.mainBuffer)?.preview(512).orEmpty(), maxLines = 30)
    }
}
