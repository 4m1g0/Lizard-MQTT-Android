package org.lizardapps.mqtt.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.unit.dp
import org.lizardapps.mqtt.LocalHub
import org.lizardapps.mqtt.Nested
import org.lizardapps.mqtt.Problem
import org.lizardapps.mqtt.ProtoField
import org.lizardapps.mqtt.R
import org.lizardapps.mqtt.Rule
import org.lizardapps.mqtt.Schema
import org.lizardapps.mqtt.SchemaInfo

private fun uses(nested: List<Nested>, id: String): Boolean = nested.any { it.decoder.schemaId == id || uses(it.nested, id) }
private fun Rule.usesSchema(id: String) = decoder.schemaId == id || uses(nested, id)

@Composable
fun SchemasScreen() {
    val hub = LocalHub.current
    val ui = LocalUi.current
    val scope = rememberCoroutineScope()
    val schemas by hub.schemas.collectAsState()
    val infos by hub.schemaInfo.collectAsState()
    var removing by remember { mutableStateOf<Schema?>(null) }
    val files = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) scope.attempt(ui) { hub.addSchemas(uris) }
    }
    val folder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) scope.attempt(ui) { hub.addSchemaFolder(uri) }
    }
    Column(Modifier.fillMaxSize()) {
        ScreenBar(stringResource(R.string.frame_schemas), ui::back)
        LazyColumn(Modifier.fillMaxWidth().testTag("schemas")) {
            item {
                Column(Modifier.padding(16.dp), Arrangement.spacedBy(8.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton({ files.launch(arrayOf("*/*")) }, Modifier.weight(1f).heightIn(min = 48.dp)) { Text(stringResource(R.string.frame_add_files)) }
                        OutlinedButton({ folder.launch(null) }, Modifier.weight(1f).heightIn(min = 48.dp)) { Text(stringResource(R.string.frame_add_folder)) }
                    }
                    Text(stringResource(R.string.frame_schemas_hint), color = Dim, style = MaterialTheme.typography.bodySmall)
                }
                HorizontalDivider(color = Line)
            }
            if (schemas.isEmpty()) item { Text(stringResource(R.string.frame_no_schemas), Modifier.padding(16.dp), color = Dim) }
            items(schemas, key = { it.id }) { schema -> SchemaItem(schema, infos[schema.id]) { removing = schema } }
        }
    }
    removing?.let { schema ->
        val rules = hub.settings.value.rules.filter { it.usesSchema(schema.id) }.joinToString { it.name }
        val warning = if (rules.isEmpty()) "" else " " + stringResource(R.string.frame_schema_used, rules)
        ConfirmDialog(
            stringResource(R.string.frame_remove_named, schema.name), stringResource(R.string.frame_remove_schema_text) + warning,
            stringResource(R.string.frame_remove), true, { scope.attempt(ui) { hub.removeSchema(schema.id) } }, { removing = null },
        )
    }
}

@Composable
private fun SchemaItem(schema: Schema, info: SchemaInfo?, remove: () -> Unit) {
    var open by rememberSaveable { mutableStateOf(info?.ok == false) }
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().clickable { open = !open }.heightIn(min = 56.dp).padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(if (open) "▾" else "▸", color = Dim)
            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                Text(schema.name)
                MonoText("${if (schema.kind == Schema.KAITAI) "Kaitai" else "Protobuf"} · ${schema.entry}", color = Dim, maxLines = 1)
            }
            Text(
                stringResource(if (info == null) R.string.frame_loading else if (info.ok) R.string.frame_loaded else R.string.frame_failed),
                color = if (info == null) Dim else if (info.ok) Good else Bad, style = MaterialTheme.typography.labelMedium,
            )
            SymbolButton("✕", stringResource(R.string.frame_remove_named, schema.name), remove)
        }
        if (open) Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 8.dp)) {
            info?.error?.let { MonoText(it, color = Bad) }
            info?.types?.forEach { type ->
                if (schema.kind == Schema.PROTOBUF) TypeRow(schema.id, type, type, 0) else MonoText(type, Modifier.padding(vertical = 6.dp))
            }
        }
        HorizontalDivider(color = Line)
    }
}

/** A message type, or a field with one: its fields show when it is opened. [depth] bounds what a recursive type can unfold. */
@Composable
private fun TypeRow(schemaId: String, typeName: String, label: String, depth: Int, detail: String? = null) {
    var open by rememberSaveable { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().clickable(depth < 8) { open = !open }.heightIn(min = 40.dp).padding(start = (depth * 12).dp), verticalAlignment = Alignment.CenterVertically) {
        Text(if (open) "▾ " else "▸ ", color = Dim)
        Column {
            MonoText(label)
            detail?.let { Text(it, color = Dim, style = MaterialTheme.typography.bodySmall) }
        }
    }
    if (open) Fields(schemaId, typeName, depth + 1)
}

@Composable
private fun Fields(schemaId: String, typeName: String, depth: Int) {
    val hub = LocalHub.current
    val result by produceState<Result<List<ProtoField>>?>(null, schemaId, typeName) {
        value = try { Result.success(hub.describeType(schemaId, typeName)) } catch (e: Problem) { Result.failure(e) }
    }
    val indent = Modifier.padding(start = (depth * 12).dp)
    result?.exceptionOrNull()?.let { MonoText(it.message!!, indent, color = Bad) }
    result?.getOrNull()?.forEach { f ->
        val type = if (f.mapKey != null) "map<${f.mapKey}, ${f.typeName}>" else (if (f.repeated) "repeated " else if (f.optional) "optional " else "") + f.typeName
        val line = "${f.number}  ${f.name}: $type"
        val detail = listOfNotNull(f.oneof?.let { "oneof $it" }, f.enumValues?.joinToString(), f.comment).joinToString(" · ").ifEmpty { null }
        if (f.messageType != null) TypeRow(schemaId, f.messageType, line, depth, detail)
        else Column(indent.padding(vertical = 4.dp)) {
            MonoText(line)
            detail?.let { Text(it, color = Dim, style = MaterialTheme.typography.bodySmall) }
        }
    }
}
