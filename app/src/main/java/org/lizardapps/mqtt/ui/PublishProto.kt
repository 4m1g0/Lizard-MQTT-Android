package org.lizardapps.mqtt.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import org.lizardapps.mqtt.LocalHub
import org.lizardapps.mqtt.Problem
import org.lizardapps.mqtt.ProtoField
import org.lizardapps.mqtt.R
import org.lizardapps.mqtt.Schema

/** Schema, type, example and the fields of the type, to write the JSON of a Protobuf message. */
@Composable
fun PublishProto(state: PublishState, schemaId: String, typeName: String) {
    val hub = LocalHub.current
    val ui = LocalUi.current
    val context = LocalContext.current
    val all by hub.schemas.collectAsState()
    val info by hub.schemaInfo.collectAsState()
    val schemas = all.filter { it.kind == Schema.PROTOBUF }
    if (schemas.isEmpty()) {
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            Text(stringResource(R.string.publish_no_schema), Modifier.weight(1f), color = Dim)
            OutlinedButton({ ui.open(Over.Schemas) }, Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.publish_manage_schemas)) }
        }
        return
    }
    val types = info[schemaId]?.types.orEmpty()
    var picking by remember { mutableStateOf(false) }
    var example by remember { mutableStateOf("") }
    var pending by remember { mutableStateOf<String?>(null) }

    fun use(next: String) { state.setBody(next); example = next }
    val notLoaded = stringResource(R.string.publish_schema_missing)
    val broken = stringResource(R.string.publish_schema_errors)
    Choice(stringResource(R.string.publish_schema), schemaId, schemas.map { it.id }, { state.schemaId = it; state.typeName = "" }, Modifier.fillMaxWidth()) { id ->
        val schema = schemas.firstOrNull { it.id == id }
        if (schema == null) notLoaded else if (info[id]?.ok == false) "${schema.name} ($broken)" else schema.name
    }
    info[schemaId]?.error?.let { Text(it, color = Bad, style = MaterialTheme.typography.bodySmall) }
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        OutlinedButton({ picking = true }, Modifier.weight(1f).heightIn(min = 48.dp).testTag("publish_type"), enabled = types.isNotEmpty()) {
            MonoText(typeName.ifEmpty { stringResource(R.string.publish_no_type) }, style = MaterialTheme.typography.bodyMedium, maxLines = 1)
        }
        OutlinedButton({
            state.scope.launch {
                try {
                    val next = hub.exampleJson(schemaId, typeName)
                    if (state.body.text.isBlank() || state.body.text == example) use(next) else pending = next
                } catch (e: Problem) { state.problem = e.message }
            }
        }, Modifier.heightIn(min = 48.dp), enabled = typeName in types) { Text(stringResource(R.string.publish_example)) }
    }
    if (typeName in types) Section(stringResource(R.string.publish_fields, typeName)) {
        FieldList(state, schemaId, typeName, emptyList()) { chain ->
            when (val result = insertField(state.body.text, chain)) {
                is Insertion.Ok -> state.setBody(result.text)
                Insertion.NotJson -> state.problem = context.getString(R.string.publish_insert_not_json)
                is Insertion.NotObject -> state.problem = context.getString(R.string.publish_insert_not_object, result.name ?: context.getString(R.string.publish_body))
                is Insertion.Present -> state.problem = context.getString(R.string.publish_insert_present, result.name)
            }
        }
    }
    if (picking) TypePicker(types, { picking = false }) { state.schemaId = schemaId; state.typeName = it; picking = false }
    pending?.let { next ->
        ConfirmDialog(stringResource(R.string.publish_replace_title), stringResource(R.string.publish_replace_text, typeName),
            stringResource(R.string.publish_replace), false, { use(next) }) { pending = null }
    }
}

@Composable
private fun TypePicker(types: List<String>, dismiss: () -> Unit, pick: (String) -> Unit) {
    var search by remember { mutableStateOf("") }
    val shown = types.filter { it.contains(search, ignoreCase = true) }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(stringResource(R.string.publish_message_type)) },
        text = {
            Column {
                OutlinedTextField(search, { search = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.publish_search)) }, singleLine = true)
                LazyColumn(Modifier.heightIn(max = 320.dp)) {
                    items(shown, key = { it }) { type ->
                        Box(Modifier.fillMaxWidth().clickable { pick(type) }.heightIn(min = 48.dp), Alignment.CenterStart) { MonoText(type) }
                    }
                }
            }
        },
        confirmButton = { TextButton(dismiss) { Text(stringResource(R.string.frame_cancel)) } },
    )
}

@Composable
private fun FieldList(state: PublishState, schemaId: String, typeName: String, chain: List<ProtoField>, insert: (List<ProtoField>) -> Unit) {
    val hub = LocalHub.current
    val schemas by hub.schemas.collectAsState()
    val fields by produceState(emptyList<ProtoField>(), schemaId, typeName, schemas) {
        value = try { hub.describeType(schemaId, typeName) } catch (e: Problem) { state.problem = e.message; emptyList() }
    }
    var open by remember(schemaId, typeName) { mutableStateOf(emptySet<String>()) }
    fields.forEach { field ->
        Column(Modifier.fillMaxWidth()) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                if (field.messageType != null) SymbolButton(
                    if (field.name in open) "▾" else "▸", stringResource(R.string.publish_fields, field.name),
                    { open = if (field.name in open) open - field.name else open + field.name },
                )
                Column(Modifier.weight(1f).clickable { insert(chain + field) }.heightIn(min = 48.dp).padding(start = if (field.messageType == null) 48.dp else 0.dp),
                    Arrangement.Center) {
                    MonoText(field.name, style = MaterialTheme.typography.bodyMedium, color = Accent)
                    val type = if (field.mapKey != null) "map<${field.mapKey}, ${field.typeName}>" else (if (field.repeated) "repeated " else "") + field.typeName
                    MonoText(type + (field.oneof?.let { " · oneof $it" } ?: ""), color = Dim)
                    field.enumValues?.let { MonoText(it.joinToString(" | "), color = Dim) }
                    field.comment?.let { Text(it, color = Dim, style = MaterialTheme.typography.bodySmall, maxLines = 4, overflow = TextOverflow.Ellipsis) }
                }
            }
            val nested = field.messageType
            if (nested != null && field.name in open) Column(Modifier.padding(start = 16.dp)) { FieldList(state, schemaId, nested, chain + field, insert) }
        }
    }
}
