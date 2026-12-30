package org.lizardapps.mqtt.ui

import android.content.Context
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import org.lizardapps.mqtt.Decoded
import org.lizardapps.mqtt.Decoder
import org.lizardapps.mqtt.Field
import org.lizardapps.mqtt.LocalHub
import org.lizardapps.mqtt.Message
import org.lizardapps.mqtt.Problem
import org.lizardapps.mqtt.R
import org.lizardapps.mqtt.Session
import org.lizardapps.mqtt.Step

private enum class Tab(val label: Int) {
    FIELDS(R.string.message_fields), TEXT(R.string.message_text), BYTES(R.string.message_bytes), DIFF(R.string.message_diff), HISTORY(R.string.message_history)
}

private class Shown(val message: Message, val step: Step?, val decoded: Decoded?, val error: String? = null)

/** The message before (-1) or after (+1) this one in its topic, if it is still in memory. */
private fun neighbour(session: Session, message: Message, by: Int): Message? {
    val all = session.messages
    var i = (message.id - (all.firstOrNull()?.id ?: return null)).toInt() + by
    if (i < 0) return null
    while (i in all.indices) {
        if (all[i].topic == message.topic) return all[i]
        i += by
    }
    return null
}

/** The message by id, or the last one of the topic following the new ones. */
@Composable
fun MessageScreen(view: Over.MessageView) {
    val hub = LocalHub.current
    val ui = LocalUi.current
    val profileId = ui.profileId ?: return
    val version by hub.version.collectAsState()
    val settings by hub.settings.collectAsState()
    val schemas by hub.schemas.collectAsState()
    val info by hub.schemaInfo.collectAsState()
    val session = hub.session(profileId)

    // The id of the message stayed on; -1 follows the last one.
    var pinned by rememberSaveable(view) { mutableStateOf(view.id ?: -1L) }
    var shown by remember(view) { mutableStateOf<Shown?>(null) }
    val message = remember(version, pinned, view) {
        // It may have been discarded: what is on screen stays.
        if (pinned < 0) session.find(view.topic)?.let { n -> if (n.cut) shown?.message?.takeIf { it.id == n.last?.id } else n.last }
        else session.get(pinned)?.takeIf { it.id == pinned && it.topic == view.topic } ?: shown?.message?.takeIf { it.id == pinned }
    }

    var chosen by rememberSaveable(view.topic) { mutableStateOf<String?>(null) }
    val choice = remember(chosen) { chosen?.let { Json.decodeFromString<Decoder>(it) } }
    val problem = choice?.let { decoderProblem(it, schemas, info) }
    val step = remember(choice, problem) { if (choice != null && problem == null) Step(decoder = choice) else null }
    val rule = matchingRule(settings.rules, profileId, view.topic)

    val target by rememberUpdatedState(message)
    LaunchedEffect(view, profileId, pinned, step, settings.rules, info) {
        // At most 5 decodings a second, one after another: an old answer cannot arrive after a newer one.
        snapshotFlow { target }.filterNotNull().conflate().collect { m ->
            shown = try { Shown(m, step, hub.decode(profileId, m, step)) } catch (e: Problem) { Shown(m, step, null, e.message) }
            delay(200)
        }
    }
    // While the next one is decoded the one before stays, or the tabs would be lost.
    val current = shown

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val height = maxHeight
        val wide = maxWidth >= 700.dp
        Column(Modifier.fillMaxSize()) {
            val header: @Composable (Modifier) -> Unit = { modifier ->
                Box(modifier) {
                    Column {
                        Header(
                            profileId, view.topic, message, pinned < 0, step ?: rule?.step, step,
                            onStep = { by -> message?.let { neighbour(session, it, by) }?.let { pinned = it.id } },
                            canStep = { by -> message != null && neighbour(session, message, by) != null },
                            onFollow = { pinned = if (pinned < 0) message?.id ?: -1 else -1 },
                        )
                    }
                }
            }
            val picker: @Composable (Modifier) -> Unit = { modifier ->
                if (message != null) Row(modifier.padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    DecoderPicker(
                        choice, { chosen = it?.let { d -> Json.encodeToString(Decoder.serializer(), d) } }, Modifier.weight(1f),
                        automatic = rule?.let { stringResource(R.string.message_automatic_rule, it.name) } ?: stringResource(R.string.message_automatic),
                    )
                    if (choice != null) TextButton({ ui.open(Over.RuleEditor(topic = view.topic, step = step)) }, enabled = step != null) {
                        Text(stringResource(R.string.message_save_rule))
                    } else TextButton({ ui.open(Over.RuleEditor(ruleId = rule?.id, topic = view.topic)) }) {
                        Text(stringResource(if (rule != null) R.string.message_edit_rule else R.string.message_new_rule))
                    }
                }
            }
            // On a wide screen they go side by side: the height is what is short there.
            val top = Modifier.heightIn(max = height * 0.45f).verticalScroll(rememberScrollState())
            if (wide) Row(top, verticalAlignment = Alignment.CenterVertically) {
                header(Modifier.weight(1f))
                picker(Modifier.width(360.dp))
            } else Column(top) {
                header(Modifier.fillMaxWidth())
                picker(Modifier.fillMaxWidth())
            }
            HorizontalDivider(color = Line)
            val decoded = current?.decoded
            when {
                message == null -> EmptyState(stringResource(if (pinned < 0 && session.find(view.topic)?.cut != true) R.string.message_none else R.string.message_gone))
                problem != null -> EmptyState(stringResource(problem.text, *problem.args.toTypedArray()))
                current?.error != null -> EmptyState(current.error)
                decoded == null -> EmptyState(stringResource(R.string.message_decoding))
                else -> Content(profileId, view.topic, current.message, decoded, step, rule?.step, rule?.id, { pinned = it })
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
private fun Header(
    profileId: String, topic: String, message: Message?, following: Boolean, publishStep: Step?, step: Step?,
    onStep: (Int) -> Unit, canStep: (Int) -> Boolean, onFollow: () -> Unit,
) {
    val ui = LocalUi.current
    val context = LocalContext.current
    val copied = stringResource(R.string.message_topic_copied)
    val swipe by rememberUpdatedState(onStep)
    Column(
        Modifier.fillMaxWidth().testTag("header").pointerInput(Unit) {
            var dragged = 0f
            detectHorizontalDragGestures(
                onDragStart = { dragged = 0f },
                // To the right goes back, as in a gallery.
                onDragEnd = { if (dragged > 60.dp.toPx()) swipe(-1) else if (dragged < -60.dp.toPx()) swipe(1) },
            ) { _, by -> dragged += by }
        },
    ) {
        Row(Modifier.padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            SymbolButton("←", stringResource(R.string.frame_back), { ui.back() })
            MonoText(
                topic,
                Modifier.weight(1f).combinedClickable(onLongClick = { if (copyText(context, topic)) ui.tell(copied) }) {}.padding(vertical = 8.dp),
                style = MaterialTheme.typography.bodyMedium, maxLines = 3,
            )
            SymbolButton("‹", stringResource(R.string.message_previous), { onStep(-1) }, enabled = canStep(-1))
            SymbolButton("›", stringResource(R.string.message_next), { onStep(1) }, enabled = canStep(1))
            if (message != null) Actions(profileId, message, publishStep, step)
        }
        if (message == null) return@Column
        FlowRow(Modifier.padding(horizontal = 12.dp), Arrangement.spacedBy(10.dp), itemVerticalAlignment = Alignment.CenterVertically) {
            val meta = listOfNotNull(
                formatTime(message.time), formatSize(message.payload.size), "QoS ${message.qos}",
                stringResource(R.string.message_retained).takeIf { message.retain },
                stringResource(R.string.message_duplicate).takeIf { message.dup },
                stringResource(if (message.out) R.string.message_sent else R.string.message_received),
            )
            meta.forEach { Text(it, color = Dim, style = MaterialTheme.typography.bodySmall) }
            Text(
                stringResource(if (following) R.string.message_following else R.string.message_paused),
                Modifier.clickable(role = Role.Switch, onClick = onFollow).heightIn(min = 40.dp).padding(vertical = 10.dp).testTag("follow"),
                color = if (following) Good else Warn, style = MaterialTheme.typography.labelLarge,
            )
        }
        val p = message.properties ?: return@Column
        val entries = listOfNotNull(
            p.contentType?.let { stringResource(R.string.message_content_type) to it },
            p.responseTopic?.let { stringResource(R.string.message_response_topic) to it },
            p.correlationData?.let { stringResource(R.string.message_correlation) to it },
            p.messageExpiryInterval?.let { stringResource(R.string.message_expiry) to "$it s" },
            p.payloadFormatIndicator?.let { stringResource(R.string.message_utf8) to it.toString() },
        ) + p.userProperties.orEmpty().map { it.first() to it.last() }
        for ((name, value) in entries) MonoText("$name: $value", Modifier.padding(horizontal = 12.dp))
    }
}

private const val MAX_SHARED = 100_000

private fun share(context: Context, text: String) =
    context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), null))

@Composable
private fun Actions(profileId: String, message: Message, publishStep: Step?, step: Step?) {
    val hub = LocalHub.current
    val ui = LocalUi.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var open by remember { mutableStateOf(false) }
    // Kept by id: the chooser of the file can outlive this activity.
    var saving by rememberSaveable { mutableStateOf(-1L) }
    var bytes by remember { mutableStateOf<ByteArray?>(null) }
    val gone = stringResource(R.string.message_gone)
    val tooBig = stringResource(R.string.message_too_big)
    val notText = stringResource(R.string.message_not_text)
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val payload = bytes ?: hub.session(profileId).get(saving)?.takeIf { it.id == saving }?.payload
        if (payload == null) ui.tell(gone) else scope.attempt(ui) { hub.writeFile(uri, payload) }
    }

    fun copy(length: Long, text: () -> String?) {
        if (length > MAX_CLIP) return ui.tell(tooBig)
        val value = text() ?: return ui.tell(notText)
        if (!copyText(context, value)) ui.tell(tooBig)
    }

    Box {
        SymbolButton("⋮", stringResource(R.string.message_actions), { open = true })
        DropdownMenu(open, { open = false }) {
            @Composable
            fun item(label: Int, action: () -> Unit) = DropdownMenuItem({ Text(stringResource(label)) }, { open = false; action() })
            val payload = message.payload
            item(R.string.message_copy_text) { copy(payload.size.toLong()) { asText(payload) } }
            item(R.string.message_copy_hex) { copy(payload.size * 3L) { hexString(payload) } }
            item(R.string.message_copy_base64) { copy(payload.size * 4L / 3) { base64String(payload) } }
            item(R.string.message_share) {
                if (payload.size > MAX_SHARED / 3) ui.tell(tooBig) else share(context, asText(payload) ?: hexString(payload))
            }
            item(R.string.message_save_file) { saving = message.id; bytes = payload; save.launch(message.topic.replace(Regex("[^\\w.-]+"), "_") + ".bin") }
            item(R.string.message_to_publisher) {
                scope.attempt(ui) {
                    val root = hub.decode(profileId, message, step).root
                    val body = publisherBody(hub, message.payload, publishStep, root)
                    ui.publish(Draft(message.topic, message.qos, message.retain, body, message.properties?.responseTopic.orEmpty()))
                }
            }
        }
    }
}

private fun bufferOwner(node: Field, index: Int): String? {
    for (child in node.children.orEmpty()) {
        if (child.buffer == index && node.buffer != index) return node.path.ifEmpty { node.name }
        bufferOwner(child, index)?.let { return it }
    }
    return null
}

/** The tabs under the header. */
@Composable
private fun Content(
    profileId: String, topic: String, message: Message, decoded: Decoded, step: Step?, ruleStep: Step?, ruleId: String?, onPick: (Long) -> Unit,
) {
    val hub = LocalHub.current
    val ui = LocalUi.current
    val root = decoded.root
    val tabs = Tab.entries.filter { (it != Tab.FIELDS || root != null) && (it != Tab.TEXT || root != null || decoded.text != null) }
    var wanted by rememberSaveable(topic) { mutableStateOf<Tab?>(null) }
    val tab = wanted?.takeIf { it in tabs } ?: when {
        root != null -> Tab.FIELDS
        decoded.text != null && decoded.format != "hex" -> Tab.TEXT
        else -> Tab.BYTES
    }
    var selected by rememberSaveable(topic) { mutableStateOf<String?>(null) }
    var reveal by remember(topic) { mutableStateOf<Reveal?>(null) }
    var chosenBuffer by rememberSaveable(topic) { mutableStateOf(-1) }
    var jump by remember(topic) { mutableStateOf<HexJump?>(null) }
    var tapped by rememberSaveable(topic) { mutableStateOf(-1) }
    val buffer = if (chosenBuffer in decoded.buffers.indices) chosenBuffer else decoded.mainBuffer
    val node = remember(root, selected) { selected?.let { path -> root?.let { pathChain(it, path).lastOrNull() } } }

    fun toBytes(at: Int, inBuffer: Int) { chosenBuffer = inBuffer; jump = HexJump(at); wanted = Tab.BYTES }

    Column(Modifier.fillMaxSize()) {
        if (!decoded.ok) Text(
            decoded.error.orEmpty() + if (root != null || decoded.text != null) " " + stringResource(R.string.message_partial) else "",
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp), color = Bad, style = MaterialTheme.typography.bodySmall,
        )
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
            for (t in tabs) Box(
                Modifier.clickable(role = Role.Tab) { wanted = t }.semantics { this.selected = t == tab }
                    .heightIn(min = 44.dp).widthIn(min = 64.dp).padding(horizontal = 10.dp),
                Alignment.Center,
            ) { Text(stringResource(t.label), color = if (t == tab) Accent else Dim, style = MaterialTheme.typography.labelLarge) }
        }
        HorizontalDivider(color = Line)

        val selector: @Composable () -> Unit = selector@{
            if (decoded.buffers.size <= 1) return@selector
            val received = stringResource(R.string.message_buffer_received)
            val after = stringResource(R.string.message_buffer_after)
            val intermediate = stringResource(R.string.message_buffer_step)
            val transforms = (step ?: ruleStep)?.transforms.orEmpty()
            Choice(
                stringResource(R.string.message_buffer), buffer, decoded.buffers.indices.toList(), { chosenBuffer = it; tapped = -1 },
                Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            ) { i ->
                val name = when {
                    i == 0 -> received
                    i <= transforms.size -> after.format(transforms[i - 1].op)
                    else -> root?.let { bufferOwner(it, i) } ?: intermediate.format(i)
                }
                "$name (${formatSize(decoded.buffers[i].size)})"
            }
        }

        when (tab) {
            Tab.FIELDS -> BoxWithConstraints(Modifier.fillMaxSize()) {
                val tree: @Composable (Modifier) -> Unit = { m -> FieldTree(root!!, m, selected, reveal) { selected = it.path } }
                val detail: @Composable (Modifier) -> Unit = { m ->
                    if (node != null) FieldDetail(
                        node, decoded, m,
                        onChart = { ui.addToChart(Series(profileId, topic, node.path)) },
                        // With a decoder chosen for this look, or without a rule, a new one is made.
                        onDecodeAs = {
                            ui.open(Over.RuleEditor(if (step == null) ruleId else null, topic, step, anyIndex(node.path)))
                        },
                        onBytes = { tapped = node.range!![0]; toBytes(node.range[0], node.buffer) },
                        onClose = { selected = null },
                    )
                }
                if (maxWidth >= 700.dp) Row {
                    tree(Modifier.weight(1f))
                    if (node != null) detail(Modifier.width(340.dp).verticalScroll(rememberScrollState()))
                } else {
                    val tall = maxHeight
                    Column {
                        tree(Modifier.weight(1f))
                        detail(Modifier.heightIn(max = tall * 0.55f).verticalScroll(rememberScrollState()))
                    }
                }
            }
            Tab.TEXT -> TextContent(decoded)
            Tab.BYTES -> Column {
                selector()
                val bytes = decoded.buffers.getOrElse(buffer) { ByteArray(0) }
                val field = remember(root, buffer, tapped) { if (tapped < 0) null else root?.let { deepestFieldAt(it, buffer, tapped) } }
                HexView(
                    bytes, highlight = node?.takeIf { it.buffer == buffer }?.range, jump = jump,
                    onPick = { at -> tapped = at; root?.let { deepestFieldAt(it, buffer, at) }?.let { selected = it.path } },
                ) {
                    if (field != null) Row(verticalAlignment = Alignment.CenterVertically) {
                        MonoText("${field.path.ifEmpty { field.name }} = ${displayValue(field)}", Modifier.weight(1f).testTag("picked-field"), maxLines = 3)
                        TextButton({ selected = field.path; reveal = Reveal(field.path); wanted = Tab.FIELDS }) {
                            Text(stringResource(R.string.message_go_field)) }
                    }
                }
            }
            Tab.DIFF -> Column {
                selector()
                val version by hub.version.collectAsState()
                val previous = remember(message, version) { neighbour(hub.session(profileId), message, -1) }
                DiffContent(profileId, decoded, previous, step, buffer) { toBytes(it, buffer) }
            }
            Tab.HISTORY -> HistoryList(profileId, topic, message.id, onPick)
        }
    }
}

/** The chosen field: its value, its bytes and what can be done with it. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FieldDetail(
    node: Field, decoded: Decoded, modifier: Modifier, onChart: () -> Unit, onDecodeAs: () -> Unit, onBytes: () -> Unit, onClose: () -> Unit,
) {
    val ui = LocalUi.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val tooBig = stringResource(R.string.message_too_big)
    val bytes = decoded.buffers.getOrNull(node.buffer)
    val range = node.range
    Column(modifier.fillMaxWidth().testTag("field-detail")) {
        HorizontalDivider(color = Line)
        Row(Modifier.padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            MonoText(node.path.ifEmpty { node.name }, Modifier.weight(1f), color = Accent, maxLines = 3)
            SymbolButton("✕", stringResource(R.string.message_close), onClose)
        }
        Column(Modifier.padding(horizontal = 12.dp)) {
            MonoText(displayValue(node), maxLines = 6)
            if (bytes != null && range != null) HexStrip(bytes, range[0], range[1])
        }
        FlowRow(Modifier.padding(horizontal = 4.dp)) {
            TextButton({
                scope.attempt(ui) { if (!copyText(context, withContext(Dispatchers.Default) { copyValue(node) })) ui.tell(tooBig) }
            }) { Text(stringResource(R.string.message_copy_value)) }
            TextButton({ copyText(context, node.path.ifEmpty { node.name }) }) { Text(stringResource(R.string.message_copy_path)) }
            if (node.path.isNotEmpty() && node.kind in listOf("number", "boolean", "enum")) TextButton(onChart) {
                Text(stringResource(R.string.message_add_chart)) }
            if (node.path.isNotEmpty() && node.kind == "bytes") TextButton(onDecodeAs) { Text(stringResource(R.string.message_decode_as)) }
            if (bytes != null && range != null) TextButton(onBytes) { Text(stringResource(R.string.message_show_bytes)) }
        }
    }
}
