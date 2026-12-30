package org.lizardapps.mqtt.ui

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import org.lizardapps.mqtt.LastWill
import org.lizardapps.mqtt.Link
import org.lizardapps.mqtt.LocalHub
import org.lizardapps.mqtt.Profile
import org.lizardapps.mqtt.R
import org.lizardapps.mqtt.Subscription
import org.lizardapps.mqtt.Transport
import org.lizardapps.mqtt.validFilter
import org.lizardapps.mqtt.validTopic
import java.io.ByteArrayInputStream
import java.net.URLDecoder
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate

/** The profile being edited; the numbers are text while they are typed. [password] and [key]: null = as saved, "" = remove. */
data class ConnectionForm(
    val profile: Profile, val port: String = profile.port.toString(), val keepalive: String = profile.keepaliveS.toString(),
    val password: String? = null, val key: String? = null,
) {
    fun withTransport(transport: Transport) =
        copy(profile = profile.copy(transport = transport), port = if (port == profile.transport.port.toString()) transport.port.toString() else port)

    val hostBad get() = profile.host.isBlank() || profile.host.trim().any { it.isWhitespace() || it == '/' }
    val portBad get() = port.toIntOrNull()?.let { it in 1..65535 } != true
    val pathBad get() = profile.transport.webSocket && !profile.wsPath.startsWith("/")
    val keepaliveBad get() = keepalive.toIntOrNull()?.let { it in 0..65535 } != true
    val willBad get() = profile.will?.let { !validTopic(it.topic) } == true
    fun filterBad(i: Int) = profile.subscriptions[i].topic.let { t -> !validFilter(t) || profile.subscriptions.indexOfFirst { it.topic == t } < i }
    val valid get() = !hostBad && !portBad && !pathBad && !keepaliveBad && !willBad && profile.subscriptions.indices.none { filterBad(it) }

    fun result(): Profile {
        val host = profile.host.trim()
        return profile.copy(name = profile.name.trim().ifEmpty { host }, host = host, port = port.toInt(), keepaliveS = keepalive.toInt())
    }
}

private val Transport.webSocket get() = this == Transport.WS || this == Transport.WSS
private val Transport.secure get() = this == Transport.MQTTS || this == Transport.WSS

private val URL = Regex("""(mqtts?|tcp|ssl|wss?)://(?:([^/]*)@)?(\[[^\]]+\]|[^:/?#@\s]+)(?::(\d+))?(/\S*)?""", RegexOption.IGNORE_CASE)

/** A lone '%' is part of the password, not an escape; nor is '+' a space. */
private fun unescape(text: String) = URLDecoder.decode(text.replace(Regex("%(?![0-9a-fA-F]{2})"), "%25").replace("+", "%2B"), "UTF-8")

/** The form with what a URL such as mqtts://user:pass@host:8883 says, or null if the text is not one. */
fun ConnectionForm.fromUrl(text: String): ConnectionForm? {
    val (scheme, user, host, port, path) = URL.matchEntire(text.trim())?.destructured ?: return null
    val transport = when (scheme.lowercase()) {
        "mqtt", "tcp" -> Transport.MQTT
        "mqtts", "ssl" -> Transport.MQTTS
        "ws" -> Transport.WS
        else -> Transport.WSS
    }
    var p = profile.copy(transport = transport, host = host.removeSurrounding("[", "]"))
    if (user.isNotEmpty()) p = p.copy(username = unescape(user.substringBefore(':')))
    if (transport.webSocket && path.length > 1) p = p.copy(wsPath = path)
    return copy(profile = p, port = port.ifEmpty { transport.port.toString() }, password = if (':' in user) unescape(user.substringAfter(':')) else password)
}

/** The subject of the first certificate of a PEM text, or null. */
private fun subject(pem: String): String? = try {
    (CertificateFactory.getInstance("X.509").generateCertificate(ByteArrayInputStream(pem.toByteArray())) as X509Certificate).subjectX500Principal.name
} catch (_: CertificateException) {
    null                                // the size is shown instead; the connection tells what is wrong with it
}

@Composable
fun ConnectionEditorScreen(profileId: String?) {
    val hub = LocalHub.current
    val ui = LocalUi.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val saved = remember { hub.profiles.value.firstOrNull { it.id == profileId } }
    var initial by remember { mutableStateOf(ConnectionForm(saved ?: Profile())) }
    var form by remember { mutableStateOf(initial) }
    var tried by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var leaving by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var copied by remember { mutableStateOf(false) }
    val p = form.profile
    val link = hub.status.value[p.id]?.link ?: Link.DISCONNECTED
    fun change(profile: Profile) { form = form.copy(profile = profile) }

    fun save(connect: Boolean) {
        form.fromUrl(p.host)?.let { form = it }
        tried = true
        if (!form.valid) { ui.tell(resources.getString(R.string.frame_correct)); return }
        busy = true
        scope.attempt(ui) {
            try {
                val live = hub.status.value[form.profile.id]?.link.let { it != null && it != Link.DISCONNECTED && it != Link.OFFLINE }
                val result = hub.saveProfile(form.result(), form.password, form.key)
                // Kept in the form: if connecting fails, saving again must not make a second connection.
                form = ConnectionForm(result)
                initial = form
                ui.profileId = result.id
                if (connect) {
                    if (live) hub.disconnect(result.id)
                    hub.connect(result.id)
                } else if (live) {
                    ui.tell(resources.getString(R.string.frame_saved_live))
                }
                ui.back()
            } finally {
                busy = false
            }
        }
    }

    fun leave() { if (form != initial) leaving = true else ui.back() }
    BackHandler(form != initial) { leaving = true }

    Column(Modifier.fillMaxSize()) {
        ScreenBar(stringResource(if (p.id.isEmpty()) R.string.frame_new_connection else R.string.frame_edit_connection), ::leave) {
            TextButton({ save(false) }, enabled = !busy) { Text(stringResource(R.string.frame_save)) }
            if (p.id.isNotEmpty()) Box {
                SymbolButton("⋮", stringResource(R.string.frame_menu), { menu = true })
                DropdownMenu(menu, { menu = false }) {
                    val copyName = stringResource(R.string.frame_copy_name, p.name)
                    DropdownMenuItem({ Text(stringResource(R.string.frame_duplicate)) }, {
                        menu = false
                        copied = p.hasPassword && form.password.isNullOrEmpty() || p.hasKey && form.key.isNullOrEmpty()
                        form = form.copy(
                            profile = p.copy(id = "", name = copyName, trusted = "", hasPassword = false, hasKey = false),
                            password = form.password?.ifEmpty { null }, key = form.key?.ifEmpty { null },
                        )
                    })
                    DropdownMenuItem({ Text(stringResource(R.string.frame_delete), color = Bad) }, { menu = false; deleting = true })
                }
            }
        }
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp), Arrangement.spacedBy(8.dp)) {
            Field(R.string.frame_name, p.name, "name") { change(p.copy(name = it)) }
            Choice(stringResource(R.string.frame_transport), p.transport, Transport.entries, { form = form.withTransport(it) }, Modifier.fillMaxWidth()) { t ->
                t.scheme + when (t) { Transport.MQTT -> " (TCP)"; Transport.MQTTS -> " (TLS)"; Transport.WS -> " (WebSocket)"; Transport.WSS -> " (WebSocket, TLS)" }
            }
            Field(
                R.string.frame_host, p.host, "host", mono = true, type = KeyboardType.Uri, error = if (tried && form.hostBad) R.string.frame_bad_host else null,
                modifier = Modifier.onFocusChanged { if (!it.isFocused) form.fromUrl(form.profile.host)?.let { f -> form = f } },
            ) { text ->
                // More than one character at once is a paste: a URL typed by hand is taken when the field is left.
                form = (if (text.length - p.host.length > 1) form.fromUrl(text) else null) ?: form.copy(profile = p.copy(host = text))
            }
            Field(R.string.frame_port, form.port, "port", type = KeyboardType.Number, error = if (form.portBad) R.string.frame_bad_port else null) {
                form = form.copy(port = it)
            }
            if (p.transport.webSocket) Field(R.string.frame_ws_path, p.wsPath, "wsPath", mono = true, error = if (form.pathBad) R.string.frame_bad_path else null) {
                change(p.copy(wsPath = it))
            }
            Field(R.string.frame_username, p.username, "username") { change(p.copy(username = it)) }
            Password(form) { form = form.copy(password = it) }
            if (copied) Text(stringResource(R.string.frame_not_copied), color = Warn)

            Column {
                Section(stringResource(R.string.frame_subscriptions) + " (${p.subscriptions.size})", startOpen = true) { Subscriptions(form, tried, ::change) }
                if (p.transport.secure) Section(stringResource(R.string.frame_tls)) {
                    Text(
                        stringResource(if (p.trusted.isEmpty()) R.string.frame_trust_hint else R.string.frame_trusted),
                        color = Dim, style = MaterialTheme.typography.bodySmall,
                    )
                    if (p.trusted.isNotEmpty()) {
                        MonoText(p.trusted)
                        TextButton({ change(p.copy(trusted = "")) }) { Text(stringResource(R.string.frame_trust_forget)) }
                    }
                    Pem(R.string.frame_ca, p.caPem, false) { change(p.copy(caPem = it)) }
                    Pem(R.string.frame_cert, p.certPem, false) { change(p.copy(certPem = it)) }
                    Pem(R.string.frame_key, form.key ?: "", form.key == null && p.hasKey) { form = form.copy(key = it) }
                }
                Section(stringResource(R.string.frame_session), startOpen = tried && form.keepaliveBad) {
                    val versions = listOf(5, 4)
                    Choice(stringResource(R.string.frame_mqtt_version), p.protocolVersion, versions, { change(p.copy(protocolVersion = it)) }) {
                        if (it == 4) "MQTT 3.1.1" else "MQTT 5"
                    }
                    Field(R.string.frame_client_id, p.clientId, "clientId", mono = true, hint = R.string.frame_random) { change(p.copy(clientId = it)) }
                    Field(
                        R.string.frame_keepalive, form.keepalive, "keepalive", type = KeyboardType.Number,
                        error = if (form.keepaliveBad) R.string.frame_bad_keepalive else null,
                    ) { form = form.copy(keepalive = it) }
                    Check(R.string.frame_clean, p.clean) { change(p.copy(clean = it)) }
                }
                Section(stringResource(R.string.frame_will), startOpen = tried && form.willBad) { Will(p.will, tried && form.willBad) { change(p.copy(will = it)) } }
            }
            Button({ save(true) }, Modifier.fillMaxWidth().heightIn(min = 48.dp), enabled = !busy && link != Link.OFFLINE) {
                Text(stringResource(R.string.frame_save_connect))
            }
        }
    }
    if (leaving) ConfirmDialog(
        stringResource(R.string.frame_discard_title), stringResource(R.string.frame_discard_text), stringResource(R.string.frame_discard), true,
        { ui.back() }, { leaving = false },
    )
    if (deleting) ConfirmDialog(
        stringResource(R.string.frame_delete_title), stringResource(R.string.frame_delete_text, p.name), stringResource(R.string.frame_delete), true,
        { scope.attempt(ui) { hub.removeProfile(p.id); ui.back() } }, { deleting = false },
    )
}

@Composable
private fun Field(
    label: Int, value: String, tag: String, modifier: Modifier = Modifier, mono: Boolean = false, type: KeyboardType = KeyboardType.Text, error: Int? = null,
    hint: Int? = null, onChange: (String) -> Unit,
) {
    OutlinedTextField(
        value, onChange, modifier.fillMaxWidth().testTag(tag), label = { Text(stringResource(label)) }, singleLine = true, isError = error != null,
        supportingText = (error ?: hint)?.let { { Text(stringResource(it)) } },
        textStyle = if (mono) TextStyle(fontFamily = FontFamily.Monospace) else TextStyle.Default,
        keyboardOptions = KeyboardOptions(KeyboardCapitalization.None, autoCorrectEnabled = false, keyboardType = type),
    )
}

@Composable
private fun Check(label: Int, value: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable { onChange(!value) }.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        Checkbox(value, null)
        Text(stringResource(label), Modifier.padding(start = 12.dp))
    }
}

@Composable
private fun Password(form: ConnectionForm, onChange: (String?) -> Unit) {
    val has = form.profile.hasPassword
    var shown by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(
            form.password ?: "", { onChange(it.ifEmpty { null }) }, Modifier.weight(1f).testTag("password"),
            // The label carries it: a placeholder is only seen while the field has the focus.
            label = { Text(stringResource(R.string.frame_password) + if (has && form.password == null) " · " + stringResource(R.string.frame_password_saved) else "") },
            singleLine = true,
            visualTransformation = if (shown) VisualTransformation.None else PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Password),
        )
        if (!form.password.isNullOrEmpty()) SymbolButton(if (shown) "◉" else "◎", stringResource(R.string.frame_show_password), { shown = !shown })
    }
    if (has && form.password != "") TextButton({ onChange("") }) { Text(stringResource(R.string.frame_remove_password)) }
    if (has && form.password == "") Row(verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.frame_password_removed), Modifier.weight(1f), color = Warn)
        TextButton({ onChange(null) }) { Text(stringResource(R.string.frame_keep)) }
    }
}

/** A certificate or key taken from a file. [saved]: it is kept by the program and its contents are not shown. */
@Composable
private fun Pem(label: Int, pem: String, saved: Boolean, onChange: (String) -> Unit) {
    val hub = LocalHub.current
    val ui = LocalUi.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) scope.attempt(ui) {
            val text = hub.readFile(uri).decodeToString()
            if ("-----BEGIN" in text) onChange(text) else ui.tell(resources.getString(R.string.frame_not_pem))
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(label))
            val about = remember(pem) { if (pem.isEmpty()) null else subject(pem) ?: formatSize(pem.length) }
            MonoText(about ?: stringResource(if (saved) R.string.frame_password_saved else R.string.frame_none), color = Dim, maxLines = 2)
        }
        OutlinedButton({ pick.launch(arrayOf("*/*")) }) { Text(stringResource(R.string.frame_choose)) }
        if (pem.isNotEmpty() || saved) SymbolButton("✕", stringResource(R.string.frame_remove_named, stringResource(label)), { onChange("") })
    }
}

@Composable
private fun Qos(value: Int, onChange: (Int) -> Unit) = Choice("QoS", value, listOf(0, 1, 2), onChange, Modifier.width(72.dp))

@Composable
private fun Subscriptions(form: ConnectionForm, tried: Boolean, change: (Profile) -> Unit) {
    val p = form.profile
    fun set(i: Int, s: Subscription) = change(p.copy(subscriptions = p.subscriptions.mapIndexed { j, old -> if (i == j) s else old }))
    p.subscriptions.forEachIndexed { i, s ->
        val bad = (tried || s.topic.isNotEmpty()) && form.filterBad(i)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Field(
                R.string.frame_filter, s.topic, "filter$i", Modifier.weight(1f), mono = true, type = KeyboardType.Uri,
                error = if (!bad) null else if (validFilter(s.topic)) R.string.frame_repeated_filter else R.string.frame_bad_filter,
            ) { set(i, s.copy(topic = it)) }
            Box(Modifier.padding(start = 4.dp)) { Qos(s.qos) { set(i, s.copy(qos = it)) } }
            SymbolButton("✕", stringResource(R.string.frame_remove_named, s.topic), { change(p.copy(subscriptions = p.subscriptions.filterIndexed { j, _ -> j != i })) })
        }
    }
    Row {
        TextButton({ change(p.copy(subscriptions = p.subscriptions + Subscription(""))) }) { Text(stringResource(R.string.frame_add_subscription)) }
        if (p.subscriptions.none { it.topic == "\$SYS/#" }) TextButton({ change(p.copy(subscriptions = p.subscriptions + Subscription("\$SYS/#"))) }) {
            Text(stringResource(R.string.frame_add_sys))
        }
    }
}

@Composable
private fun Will(will: LastWill?, bad: Boolean, onChange: (LastWill?) -> Unit) {
    Check(R.string.frame_send_will, will != null) { onChange(if (it) LastWill("", "") else null) }
    if (will == null) return
    Field(R.string.frame_will_topic, will.topic, "willTopic", mono = true, type = KeyboardType.Uri, error = if (bad) R.string.frame_bad_topic else null) {
        onChange(will.copy(topic = it))
    }
    OutlinedTextField(
        will.payload, { onChange(will.copy(payload = it)) }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.frame_will_payload)) },
        textStyle = TextStyle(fontFamily = FontFamily.Monospace), minLines = 2,
    )
    Row(verticalAlignment = Alignment.CenterVertically) {
        Qos(will.qos) { onChange(will.copy(qos = it)) }
        Box(Modifier.weight(1f).padding(start = 12.dp)) { Check(R.string.frame_retain, will.retain) { onChange(will.copy(retain = it)) } }
    }
}
