package org.lizardapps.mqtt

import android.Manifest
import android.content.Context
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.lizardapps.mqtt.ui.MainScreen

class MainActivity : ComponentActivity() {
    private val notifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    override fun attachBaseContext(base: Context) = super.attachBaseContext(Language.wrap(base))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Always dark, whatever the phone says.
        enableEdgeToEdge(SystemBarStyle.dark(Color.TRANSPARENT), SystemBarStyle.dark(Color.TRANSPARENT))
        show((application as App).hub)
    }

    private fun show(hub: Hub) {
        // The notification is that of the connections: nothing to ask until there is one.
        if (Build.VERSION.SDK_INT >= 33) lifecycleScope.launch {
            hub.status.first { all -> all.values.any { it.link == Link.CONNECTING || it.link == Link.CONNECTED } }
            notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        setContent { MainScreen(hub) }
    }
}
