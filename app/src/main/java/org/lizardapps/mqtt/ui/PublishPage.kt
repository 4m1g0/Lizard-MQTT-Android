package org.lizardapps.mqtt.ui

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.lizardapps.mqtt.Body
import org.lizardapps.mqtt.Encoded
import org.lizardapps.mqtt.Hub
import org.lizardapps.mqtt.LocalHub
import org.lizardapps.mqtt.Problem
import org.lizardapps.mqtt.R
import org.lizardapps.mqtt.validFilter
import org.lizardapps.mqtt.validTopic

private val PLACEHOLDERS = listOf("{{uuid}}", "{{timestamp}}", "{{timestampMs}}", "{{iso}}", "{{counter}}", "{{random:0:100}}")

@Composable
fun formatName(format: String): String = when (format) {
    "text" -> stringResource(R.string.publish_format_text)
    "json" -> "JSON"
    "hex" -> "Hex"
    "base64" -> "Base64"
    "msgpack" -> "MessagePack"
    "cbor" -> "CBOR"
    "protobuf" -> "Protobuf"
    else -> stringResource(R.string.publish_format_file)
}

/** A monospace field for topics and bytes: the keyboard must not correct nor capitalize. */
@Composable
fun PublishField(
    value: TextFieldValue, onChange: (TextFieldValue) -> Unit, label: String, modifier: Modifier = Modifier, keyboard: KeyboardType = KeyboardType.Text,
    lines: Int = 1, error: Boolean = false,
) = OutlinedTextField(
    value, onChange, modifier, label = { Text(label) }, isError = error, singleLine = lines == 1, minLines = lines, maxLines = if (lines == 1) 1 else 14,
    textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = MaterialTheme.typography.bodyMedium.fontSize),
    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false, keyboardType = keyboard),
)

private fun displayName(context: Context, uri: Uri): String =
    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
        ?: uri.lastPathSegment ?: "file"

@Composable
fun PublishPage() {
    val hub = LocalHub.current
    val ui = LocalUi.current
    val context = LocalContext.current
    val state = remember(ui) { PublishState.of(ui) }
    val profiles by hub.profiles.collectAsState()
    val status by hub.status.collectAsState()
    val schemas by hub.schemas.collectAsState()
    val info by hub.schemaInfo.collectAsState()
    state.loadHistory(context)
    ui.draft?.let { draft ->
        LaunchedEffect(draft) {
            state.load(draft.topic, draft.qos, draft.retain, draft.body, draft.responseTopic)
            ui.draft = null
        }
    }
    val profile = profiles.firstOrNull { it.id == ui.profileId }
    val unavailable = remember(profiles, status, ui.profileId) { state.unavailable(context, hub, ui.profileId) }
    val schemaId = state.protoSchema(schemas, info.values.filter { it.ok }.map { it.id }.toSet())
    val typeName = state.typeName.ifEmpty { info[schemaId]?.types?.firstOrNull() ?: "" }
    val send = { state.publish(context, hub, ui.profileId, schemaId, typeName) }

    Column(Modifier.fillMaxSize().imePadding()) {
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 4.dp).testTag("publish_form"),
            Arrangement.spacedBy(6.dp),
        ) {
            TopicInput(state, hub, ui)
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                Choice("QoS", state.qos, listOf(0, 1, 2), { state.qos = it }, Modifier.width(80.dp))
                Row(Modifier.clickable { state.retain = !state.retain }.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(state.retain, null, Modifier.padding(end = 4.dp))
                    Text(stringResource(R.string.publish_retain), maxLines = 1)
                }
                Choice(stringResource(R.string.publish_format), state.format, FORMATS, { state.format = it; state.problem = null }, Modifier.weight(1f)) { formatName(it) }
            }
            if (state.format == "protobuf") PublishProto(state, schemaId, typeName)
            if (state.format == "file") FileInput(state) else BodyInput(state)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                InsertPlaceholder(state)
                if (state.format in listOf("json", "msgpack", "cbor", "protobuf")) OutlinedButton(
                    {
                        try { state.setBody(formatJson(state.body.text)) }
                        catch (e: IllegalArgumentException) { state.problem = context.getString(R.string.publish_not_json, e.message) }
                    },
                    Modifier.heightIn(min = 48.dp), enabled = state.body.text.isNotBlank(),
                ) { Text(stringResource(R.string.publish_format_json)) }
            }
            Preview(state, hub, state.request(schemaId, typeName))
            if (profile?.protocolVersion == 5) PublishProperties(state)
            AnswerSection(state, unavailable == null, { state.publishAndWait(context, hub, ui.profileId, schemaId, typeName) })
            RepeatSection(state, unavailable == null) { state.repeat(context, hub, ui.profileId, schemaId, typeName) }
            PublishLibrary(state, state.request(schemaId, typeName))
        }
        PublishRepeats()
        HorizontalDivider(color = Line)
        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
            Button(send, Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("publish_send"), enabled = unavailable == null && !state.busy) {
                Text(
                    if (profile == null) stringResource(R.string.publish_publish) else stringResource(R.string.publish_publish_to, profile.name),
                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
            }
            val problem = state.problem.takeIf { it != unavailable }
            val sent = state.sent
            if (unavailable != null) Text(unavailable, color = Dim, style = MaterialTheme.typography.bodySmall)
            if (problem != null) Text(problem, color = Bad, style = MaterialTheme.typography.bodySmall, maxLines = 4, overflow = TextOverflow.Ellipsis)
            else if (sent != null) Text(
                stringResource(R.string.publish_sent, formatTime(sent.time), formatSize(sent.size), sent.connectionName, sent.topic),
                color = Good, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun TopicInput(state: PublishState, hub: Hub, ui: UiState) {
    var focused by remember { mutableStateOf(false) }
    var dismissed by remember { mutableStateOf("") }
    val typed = state.topic.text
    val resolved = resolvePlaceholders(typed, Values(state.uuid, System.currentTimeMillis()))
    val wrong = typed.isNotEmpty() && !validTopic(resolved)
    PublishField(
        state.topic, { if (it.text != state.topic.text) state.problem = null; state.topic = it }, stringResource(R.string.publish_topic),
        Modifier.fillMaxWidth().testTag("publish_topic").onFocusChanged { focused = it.isFocused; if (it.isFocused) state.focused = Target.TOPIC },
        KeyboardType.Uri, error = wrong,
    )
    if (focused && typed != dismissed) {
        // Not on every batch of messages: a large tree is walked whole.
        val topics = remember(typed, ui.profileId) { ui.profileId?.let { collectTopics(hub.session(it).root, typed) }.orEmpty() - typed }
        if (topics.isNotEmpty()) Column(Modifier.fillMaxWidth().heightIn(max = 192.dp).verticalScroll(rememberScrollState())) {
            topics.forEach { topic ->
                Box(Modifier.fillMaxWidth().clickable { state.topic = TextFieldValue(topic, TextRange(topic.length)); dismissed = topic }
                    .heightIn(min = 48.dp).padding(horizontal = 12.dp), Alignment.CenterStart) { MonoText(topic, maxLines = 2) }
            }
        }
    }
    if (wrong) Text(stringResource(R.string.publish_topic_wildcards), color = Bad, style = MaterialTheme.typography.bodySmall)
    if (resolved != typed) MonoText(stringResource(R.string.publish_sends_to, resolved), color = Dim)
    if ("{{" in resolved) Text(stringResource(R.string.publish_topic_placeholders), color = Warn, style = MaterialTheme.typography.bodySmall)
}

@Composable
private fun BodyInput(state: PublishState) {
    val binary = state.format == "hex" || state.format == "base64"
    PublishField(
        state.body, { if (it.text != state.body.text) state.problem = null; state.body = it }, stringResource(R.string.publish_body),
        Modifier.fillMaxWidth().testTag("publish_body").onFocusChanged { if (it.isFocused) state.focused = Target.BODY },
        if (binary) KeyboardType.Ascii else KeyboardType.Text, lines = 6,
    )
}

@Composable
private fun FileInput(state: PublishState) {
    val hub = LocalHub.current
    val context = LocalContext.current
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) state.scope.launch {
            try { state.file = FileBody(displayName(context, uri), hub.readFile(uri)); state.problem = null }
            catch (e: Problem) { state.problem = e.message }
        }
    }
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        val file = state.file
        MonoText(file?.name ?: stringResource(R.string.publish_no_file), Modifier.weight(1f), if (file == null) Dim else Color.Unspecified, maxLines = 3)
        OutlinedButton({ picker.launch(arrayOf("*/*")) }, Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.publish_choose_file)) }
    }
}

@Composable
private fun InsertPlaceholder(state: PublishState) {
    var open by remember { mutableStateOf(false) }
    Box {
        OutlinedButton({ open = true }, Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.publish_insert_placeholder)) }
        DropdownMenu(open, { open = false }) {
            PLACEHOLDERS.forEach { DropdownMenuItem({ MonoText(it, style = MaterialTheme.typography.bodyMedium) }, { open = false; state.insert(it) }) }
        }
    }
}

/** Shows the bytes that would be sent. */
@Composable
private fun Preview(state: PublishState, hub: Hub, request: Body) {
    val schemas by hub.schemas.collectAsState()
    val body = if (state.format == "file") request else withoutCounter(request.copy(text = resolvePlaceholders(request.text, Values(state.uuid, 0))))
    var result by remember { mutableStateOf<Encoded?>(null) }
    val file = state.file
    LaunchedEffect(body, schemas, file) {
        if (body.format == "file") { result = file?.let { Encoded.Ok(it.bytes) }; return@LaunchedEffect }
        delay(300)
        result = try {
            // The time of now, with the size the real one will have.
            hub.encode(withoutCounter(request.copy(text = resolvePlaceholders(request.text, Values(state.uuid, System.currentTimeMillis())))))
        } catch (e: Problem) { Encoded.Bad(e.message!!) }
    }
    Column(Modifier.fillMaxWidth().testTag("publish_preview")) {
        when (val r = result) {
            null -> {}
            is Encoded.Bad -> Text(r.error, color = Bad, style = MaterialTheme.typography.bodySmall)
            is Encoded.Ok -> {
                Text(
                    formatSize(r.payload.size) + if (r.payload.size > 64) " · " + stringResource(R.string.publish_first_bytes) else "",
                    color = Dim, style = MaterialTheme.typography.bodySmall,
                )
                if (r.payload.isNotEmpty()) MonoText(remember(r) { hexDump(r.payload) })
                if (r.payload.isEmpty() && state.retain) Text(stringResource(R.string.publish_deletes_retained), color = Warn, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
private fun AnswerSection(state: PublishState, connected: Boolean, ask: () -> Unit) {
    val ui = LocalUi.current
    Section(stringResource(R.string.publish_answer_section), startOpen = state.showAnswer) {
        val filter = state.responseTopic.text
        val resolved = resolvePlaceholders(filter, Values(state.uuid, System.currentTimeMillis()))
        val wrong = filter.isNotEmpty() && !validFilter(resolved)
        PublishField(
            state.responseTopic, { state.responseTopic = it; state.problem = null }, stringResource(R.string.publish_response_topic),
            Modifier.fillMaxWidth().testTag("publish_response").onFocusChanged { if (it.isFocused) state.focused = Target.RESPONSE },
            KeyboardType.Uri, error = wrong,
        )
        if (wrong) Text(stringResource(R.string.publish_bad_filter), color = Bad, style = MaterialTheme.typography.bodySmall)
        state.suggestion()?.let { suggestion ->
            TextButton({ state.responseTopic = TextFieldValue(suggestion) }, Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.publish_use, suggestion)) }
        }
        if (resolved != filter) MonoText(stringResource(R.string.publish_waits_on, resolved), color = Dim)
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            OutlinedTextField(
                state.timeoutS, { state.timeoutS = it }, Modifier.width(130.dp), label = { Text(stringResource(R.string.publish_timeout)) }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            )
            Button(ask, Modifier.weight(1f).heightIn(min = 48.dp).testTag("publish_wait"), enabled = connected && !state.waiting && !state.busy) {
                Text(stringResource(if (state.waiting) R.string.publish_waiting else R.string.publish_and_wait))
            }
        }
        val answer = state.answer ?: return@Section
        val message = answer.message
        if (message == null) Text(answer.error ?: "", color = Bad)
        else {
            Text(stringResource(R.string.publish_answer_in, answer.tookMs, formatSize(message.payload.size)), color = Good)
            MonoText(message.topic)
            MonoText(answer.summary, color = Dim, maxLines = 4)
            OutlinedButton({ ui.profileId = answer.profileId; ui.open(Over.MessageView(message.topic, message.id)) }, Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.publish_open_answer))
            }
        }
    }
}

@Composable
private fun RepeatSection(state: PublishState, connected: Boolean, start: () -> Unit) {
    Section(stringResource(R.string.publish_repeat_section)) {
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
            val number = KeyboardOptions(keyboardType = KeyboardType.Number)
            OutlinedTextField(state.everyMs, { state.everyMs = it }, Modifier.weight(1f), label = { Text(stringResource(R.string.publish_every)) },
                singleLine = true, keyboardOptions = number)
            OutlinedTextField(state.count, { state.count = it }, Modifier.weight(1f), label = { Text(stringResource(R.string.publish_count)) },
                singleLine = true, keyboardOptions = number)
        }
        Button(start, Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("publish_repeat"), enabled = connected && !state.busy) {
            Text(stringResource(R.string.publish_start_repeat))
        }
        if ("{{" in state.topic.text) Text(stringResource(R.string.publish_repeat_topic), color = Dim, style = MaterialTheme.typography.bodySmall)
    }
}
