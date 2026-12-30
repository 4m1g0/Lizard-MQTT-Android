package org.lizardapps.mqtt.ui

import android.app.Activity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import org.lizardapps.mqtt.Language
import org.lizardapps.mqtt.LocalHub
import org.lizardapps.mqtt.R

private const val SOURCE = "https://github.com/4m1g0/Lizard-MQTT"
private const val PRIVACY = "https://github.com/4m1g0/Lizard-MQTT-Android/blob/main/PRIVACY.md"
private val MESSAGES = 100..1_000_000
private val MEGABYTES = 16..4096

/** Chooses a file of connections and imports it. */
@Composable
fun rememberImportConnections(): () -> Unit {
    val hub = LocalHub.current
    val ui = LocalUi.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.attempt(ui) {
            val n = hub.importProfiles(uri)
            ui.tell(resources.getQuantityString(R.plurals.frame_imported, n, n))
        }
    }
    return { pick.launch(arrayOf("*/*")) }
}

@Composable
fun OptionsScreen() {
    val hub = LocalHub.current
    val ui = LocalUi.current
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val links = LocalUriHandler.current
    val settings by hub.settings.collectAsState()
    val import = rememberImportConnections()
    val session = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.attempt(ui) { ui.profileId = hub.import(uri).id; ui.go(Page.TOPICS) }
    }
    var messages by rememberSaveable { mutableStateOf(settings.maxMessages.toString()) }
    var memory by rememberSaveable { mutableStateOf(settings.maxMemoryMb.toString()) }
    Column(Modifier.fillMaxSize()) {
        ScreenBar(stringResource(R.string.frame_options), ui::back)
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp), Arrangement.spacedBy(12.dp)) {
            val languages = listOf("") + Language.ALL.map { it.first }
            val system = stringResource(R.string.frame_language_system)
            Choice(
                stringResource(R.string.frame_language), Language.of(context).takeIf { it in languages } ?: "", languages,
                { tag -> (context as? Activity)?.let { Language.set(it, tag) } }, text = { tag -> Language.ALL.firstOrNull { it.first == tag }?.second ?: system },
            )
            HorizontalDivider(color = Line)
            Text(stringResource(R.string.frame_limits), style = MaterialTheme.typography.titleSmall)
            Text(stringResource(R.string.frame_limits_hint), color = Dim, style = MaterialTheme.typography.bodySmall)
            Limit(R.string.frame_max_messages, messages, MESSAGES, "maxMessages") { messages = it }
            Limit(R.string.frame_max_memory, memory, MEGABYTES, "maxMemory") { memory = it }
            val m = messages.toIntOrNull()?.takeIf { it in MESSAGES }
            val mb = memory.toIntOrNull()?.takeIf { it in MEGABYTES }
            val changed = m != settings.maxMessages || mb != settings.maxMemoryMb
            TextButton(
                { scope.attempt(ui) { hub.saveSettings(hub.settings.value.copy(maxMessages = m!!, maxMemoryMb = mb!!)); ui.tell(context.getString(R.string.frame_saved)) } },
                enabled = m != null && mb != null && changed,
            ) { Text(stringResource(R.string.frame_apply)) }
            HorizontalDivider(color = Line)
            OutlinedButton(import, Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(stringResource(R.string.frame_import)) }
            Text(stringResource(R.string.frame_import_hint), color = Dim, style = MaterialTheme.typography.bodySmall)
            OutlinedButton({ session.launch(arrayOf("*/*")) }, Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(stringResource(R.string.frame_import_session)) }
            HorizontalDivider(color = Line)
            Text(stringResource(R.string.frame_about), style = MaterialTheme.typography.titleSmall)
            val version = context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: ""
            Text(stringResource(R.string.frame_version, stringResource(R.string.app_name), version))
            Text(stringResource(R.string.frame_licences), color = Dim, style = MaterialTheme.typography.bodySmall)
            TextButton({ links.openUri(PRIVACY) }, Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.frame_privacy)) }
            TextButton({ links.openUri(SOURCE) }, Modifier.heightIn(min = 48.dp)) { MonoText(SOURCE, color = Accent) }
        }
    }
}

@Composable
private fun Limit(label: Int, text: String, range: IntRange, tag: String, onChange: (String) -> Unit) {
    val bad = text.toIntOrNull()?.let { it in range } != true
    OutlinedTextField(
        text, onChange, Modifier.fillMaxWidth().testTag(tag), label = { Text(stringResource(label)) }, isError = bad, singleLine = true,
        supportingText = if (bad) ({ Row { Text(stringResource(R.string.frame_range, range.first, range.last)) } }) else null,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
    )
}
