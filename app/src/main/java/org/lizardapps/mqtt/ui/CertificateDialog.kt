package org.lizardapps.mqtt.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import org.lizardapps.mqtt.LocalHub
import org.lizardapps.mqtt.Profile
import org.lizardapps.mqtt.R
import org.lizardapps.mqtt.ServerCertificate
import java.text.DateFormat
import java.util.Date

/** The phone does not know the certificate of a broker: the user compares its fingerprint and decides. Nothing has been sent to the broker yet. */
@Composable
fun CertificateDialog(profile: Profile, certificate: ServerCertificate) {
    val hub = LocalHub.current
    val ui = LocalUi.current
    val scope = rememberCoroutineScope()
    val refuse = { scope.attempt(ui) { hub.disconnect(profile.id) } }
    val date = DateFormat.getDateInstance(DateFormat.MEDIUM)
    AlertDialog(
        onDismissRequest = { refuse() },
        title = { Text(stringResource(if (certificate.changed) R.string.frame_cert_changed_title else R.string.frame_cert_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
                val where = "${profile.host}:${profile.port}"
                if (certificate.changed) Text(stringResource(R.string.frame_cert_changed, where), color = Bad)
                else Text(stringResource(R.string.frame_cert_text, where))
                Text(stringResource(R.string.frame_cert_fingerprint), style = MaterialTheme.typography.titleSmall)
                SelectionContainer { MonoText(certificate.fingerprint, style = MaterialTheme.typography.bodyMedium) }
                Text(
                    stringResource(R.string.frame_cert_details, certificate.subject, certificate.issuer, date.format(Date(certificate.from)), date.format(Date(certificate.until))),
                    color = Dim, style = MaterialTheme.typography.bodySmall,
                )
                Text(stringResource(R.string.frame_cert_how), color = Dim, style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {
            TextButton({ scope.attempt(ui) { hub.trust(profile.id, certificate.fingerprint) } }) {
                Text(stringResource(R.string.frame_cert_accept), color = if (certificate.changed) Bad else Accent)
            }
        },
        dismissButton = { TextButton({ refuse() }) { Text(stringResource(R.string.frame_cancel)) } },
    )
}
