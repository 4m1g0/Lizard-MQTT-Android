package org.lizardapps.mqtt.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import org.lizardapps.mqtt.Nested
import org.lizardapps.mqtt.R
import org.lizardapps.mqtt.Step
import org.lizardapps.mqtt.Transform

private val TRANSFORMS = listOf(
    "skip" to R.string.rules_skip, "truncate" to R.string.rules_truncate, "base64" to R.string.rules_base64, "hex" to R.string.rules_hex_text,
    "gunzip" to R.string.rules_gunzip, "inflate" to R.string.rules_inflate,
)

private fun counted(op: String) = op == "skip" || op == "truncate"

@Composable
private fun Transforms(value: List<Transform>, onChange: (List<Transform>) -> Unit) {
    Text(stringResource(R.string.rules_transforms), color = Dim, style = MaterialTheme.typography.bodySmall)
    fun swap(i: Int, j: Int) = onChange(value.toMutableList().apply { this[i] = value[j]; this[j] = value[i] })
    value.forEachIndexed { i, transform ->
        val name = TRANSFORMS.firstOrNull { it.first == transform.op }?.let { stringResource(it.second) } ?: transform.op
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("${i + 1}. $name", Modifier.weight(1f))
                SymbolButton("↑", stringResource(R.string.rules_transform_up), { swap(i, i - 1) }, enabled = i > 0)
                SymbolButton("↓", stringResource(R.string.rules_transform_down), { swap(i, i + 1) }, enabled = i < value.lastIndex)
                SymbolButton("✕", stringResource(R.string.rules_transform_remove), { onChange(value.filterIndexed { j, _ -> j != i }) })
            }
            if (counted(transform.op)) OutlinedTextField(
                transform.bytes?.toString().orEmpty(),
                { typed -> onChange(value.mapIndexed { j, t -> if (j == i) t.copy(bytes = typed.filter(Char::isDigit).take(9).toIntOrNull() ?: 0) else t }) },
                Modifier.width(160.dp).testTag("transform-bytes-$i"), singleLine = true, label = { Text(stringResource(R.string.rules_byte_count)) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            )
        }
    }
    Box {
        var open by remember { mutableStateOf(false) }
        OutlinedButton({ open = true }) { Text(stringResource(R.string.rules_add_transform) + " ▾") }
        DropdownMenu(open, { open = false }) {
            for ((op, label) in TRANSFORMS) DropdownMenuItem({ Text(stringResource(label)) }, { open = false; onChange(value + Transform(op,
                if (counted(op)) 0 else null)) })
        }
    }
}

/** Transforms, decoder and the steps inside, each of which is the same again. */
@Composable
fun StepEditor(step: Step, onChange: (Step) -> Unit) {
    Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
        Transforms(step.transforms) { onChange(step.copy(transforms = it)) }
        DecoderPicker(step.decoder, { onChange(step.copy(decoder = it!!)) })
        step.nested.forEachIndexed { i, nested ->
            fun set(next: Nested?) = onChange(step.copy(nested = step.nested.mapIndexedNotNull { j, n -> if (j == i) next else n }))
            OutlinedCard(Modifier.fillMaxWidth(), border = BorderStroke(1.dp, Line)) {
                Column(Modifier.padding(start = 8.dp, end = 4.dp, top = 4.dp, bottom = 8.dp), Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.rules_nested, "${i + 1}"), Modifier.weight(1f), color = Accent)
                        TextButton({ set(null) }) { Text(stringResource(R.string.rules_nested_remove), color = Bad) }
                    }
                    OutlinedTextField(
                        nested.path, { set(nested.copy(path = it.trim())) }, Modifier.fillMaxWidth().testTag("nested-path"),
                        textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace), isError = nested.path.isEmpty(),
                        label = { Text(stringResource(R.string.rules_nested_path)) },
                    )
                    StepEditor(Step(nested.transforms, nested.decoder, nested.nested)) { set(Nested(nested.path, it.transforms, it.decoder, it.nested)) }
                }
            }
        }
        TextButton({ onChange(step.copy(nested = step.nested + Nested(""))) }) { Text(stringResource(R.string.rules_nested_add)) }
    }
}
