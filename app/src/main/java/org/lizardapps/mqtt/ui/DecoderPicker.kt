package org.lizardapps.mqtt.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import org.lizardapps.mqtt.Decoder
import org.lizardapps.mqtt.LocalHub
import org.lizardapps.mqtt.R
import org.lizardapps.mqtt.Schema

private val DECODER_FORMATS = listOf("auto", "hex", "text", "json", "msgpack", "cbor", "protobuf", "protobuf-raw", "kaitai")

@Composable
private fun decoderFormatName(format: String): String = when (format) {
    "auto" -> stringResource(R.string.rules_format_auto)
    "hex" -> stringResource(R.string.rules_format_hex)
    "text" -> stringResource(R.string.rules_format_text)
    "protobuf-raw" -> stringResource(R.string.rules_format_raw)
    "json" -> "JSON"
    "msgpack" -> "MessagePack"
    "cbor" -> "CBOR"
    "protobuf" -> "Protobuf"
    "kaitai" -> "Kaitai"
    else -> format
}

/** [value] null is the choice [automatic] ("as the rules say"), only offered when that is given. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DecoderPicker(value: Decoder?, onChange: (Decoder?) -> Unit, modifier: Modifier = Modifier, automatic: String? = null) {
    val hub = LocalHub.current
    val schemas by hub.schemas.collectAsState()
    val info by hub.schemaInfo.collectAsState()
    fun typesOf(id: String?) = info[id]?.types.orEmpty()
    fun specFor(format: String): Decoder {
        if (format != Schema.PROTOBUF && format != Schema.KAITAI) return Decoder(format)
        val id = schemas.firstOrNull { it.kind == format && info[it.id]?.ok == true }?.id ?: ""
        return Decoder(format, id, if (format == Schema.PROTOBUF) typesOf(id).firstOrNull() ?: "" else null)
    }
    FlowRow(modifier, Arrangement.spacedBy(8.dp), Arrangement.spacedBy(4.dp)) {
        Choice<String?>(
            stringResource(R.string.rules_decoder), value?.format, (if (automatic != null) listOf(null) else emptyList()) + DECODER_FORMATS,
            { format -> onChange(format?.let(::specFor)) }, Modifier.testTag("decoder-format"),
        ) { if (it == null) automatic!! else decoderFormatName(it) }
        if (value != null && (value.format == Schema.PROTOBUF || value.format == Schema.KAITAI)) {
            val usable = schemas.filter { it.kind == value.format }
            val none = stringResource(R.string.rules_no_schema)
            val missing = stringResource(R.string.rules_missing_schema)
            val broken = stringResource(R.string.rules_schema_broken)
            Choice(
                stringResource(R.string.rules_schema), value.schemaId.orEmpty(), usable.map { it.id },
                { id -> onChange(value.copy(schemaId = id, typeName = if (value.format == Schema.PROTOBUF) typesOf(id).firstOrNull() ?: "" else null)) },
                Modifier.testTag("decoder-schema"),
            ) { id ->
                val name = usable.firstOrNull { it.id == id }?.name
                when {
                    name == null -> if (id.isEmpty()) none else missing
                    info[id]?.ok == false -> broken.format(name)
                    else -> name
                }
            }
        }
        if (value?.format == Schema.PROTOBUF) {
            TypePicker(value.typeName.orEmpty(), typesOf(value.schemaId)) { onChange(value.copy(typeName = it)) }
            Row(
                Modifier.heightIn(min = 48.dp).clickable { onChange(value.copy(delimited = value.delimited != true)) }.testTag("decoder-delimited"),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Checkbox(value.delimited == true, null)
                Text(stringResource(R.string.rules_delimited), Modifier.padding(start = 4.dp, end = 8.dp))
            }
        }
    }
}

/** The types of a schema: a list with a search, as there can be hundreds. */
@Composable
private fun TypePicker(value: String, types: List<String>, onChange: (String) -> Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    var search by rememberSaveable { mutableStateOf("") }
    OutlinedButton({ open = true; search = "" }, Modifier.heightIn(min = 48.dp).testTag("decoder-type")) {
        Text(value.ifEmpty { stringResource(R.string.rules_no_type_chosen) } + " ▾", maxLines = 1)
    }
    if (!open) return
    val found = remember(types, search) { types.filter { it.contains(search.trim(), ignoreCase = true) } }
    AlertDialog(
        onDismissRequest = { open = false },
        title = { Text(stringResource(R.string.rules_type)) },
        text = {
            Column {
                if (types.size > 8) OutlinedTextField(
                    search, { search = it }, Modifier.fillMaxWidth().testTag("decoder-type-search"), singleLine = true,
                    label = { Text(stringResource(R.string.rules_search)) },
                )
                LazyColumn(Modifier.heightIn(max = 360.dp)) {
                    items(found, key = { it }) { type ->
                        MonoText(
                            type, Modifier.fillMaxWidth().clickable { open = false; onChange(type) }.padding(vertical = 14.dp),
                            color = if (type == value) Accent else Colors.onSurface,
                        )
                    }
                }
            }
        },
        confirmButton = { TextButton({ open = false }) { Text(stringResource(R.string.frame_cancel)) } },
    )
}
