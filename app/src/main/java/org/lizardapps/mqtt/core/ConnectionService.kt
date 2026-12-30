package org.lizardapps.mqtt.core

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.lizardapps.mqtt.App
import org.lizardapps.mqtt.Language
import org.lizardapps.mqtt.Link
import org.lizardapps.mqtt.MainActivity
import org.lizardapps.mqtt.R

private const val COUNT_MS = 5000L
/** How long the phone is kept awake to connect again: a broker that is off must not empty the battery. */
private const val RETRY_AWAKE_MS = 10 * 60_000L
private val WANTED = setOf(Link.CONNECTING, Link.CONNECTED, Link.RECONNECTING)

/**
 * Keeps the process alive while any connection is wanted, and the CPU and Wi-Fi awake while one is connected or has just dropped. The connections are in [RealHub].
 * Its type is specialUse: connectedDevice is for hardware near the phone, and dataSync is stopped by Android 15 after 6 hours a day.
 */
class ConnectionService : Service() {
    private val scope = MainScope()
    private val hub by lazy { (application as App).hub as RealHub }
    private var cpu: PowerManager.WakeLock? = null
    private var wifi: WifiManager.WifiLock? = null
    private var awake: Link? = null
    private var sleep: Job? = null
    private var lastStart = 0
    private var shown: String? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun attachBaseContext(base: Context) = super.attachBaseContext(Language.wrap(base))

    override fun onCreate() {
        super.onCreate()
        cpu = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "lizardmqtt:connection").apply { setReferenceCounted(false) }
        @Suppress("DEPRECATION")
        wifi = getSystemService(WifiManager::class.java).createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "lizardmqtt:connection")
            .apply { setReferenceCounted(false) }
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.core_channel), NotificationManager.IMPORTANCE_LOW))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val first = lastStart == 0
        lastStart = startId
        if (intent?.action == STOP) scope.launch { hub.disconnectAll() }
        try {
            val n = notification(text().also { shown = it })
            if (Build.VERSION.SDK_INT >= 34) startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE) else startForeground(ID, n)
        } catch (e: RuntimeException) {                             // not allowed: the connections go on without it
            Log.w("mqtt", "no foreground service", e)
            stopSelf()
            return START_NOT_STICKY
        }
        if (first) {
            scope.launch { hub.status.collect { update() } }
            scope.launch { while (true) { delay(COUNT_MS); show() } }
        }
        return START_NOT_STICKY
    }

    private fun update() {
        val links = hub.status.value.values.map { it.link }
        val need = listOf(Link.CONNECTED, Link.RECONNECTING).firstOrNull { it in links }
        if (need != awake) {
            awake = need
            sleep?.cancel()
            hold(need != null)
            if (need == Link.RECONNECTING) sleep = scope.launch { delay(RETRY_AWAKE_MS); hold(false) }
        }
        if (links.none { it in WANTED }) stopSelfResult(lastStart) else show()
    }

    private fun hold(on: Boolean) {
        if (on) { cpu?.acquire(); wifi?.acquire() } else { cpu?.takeIf { it.isHeld }?.release(); wifi?.takeIf { it.isHeld }?.release() }
    }

    private fun text(): String {
        val names = hub.profiles.value.associate { it.id to it.name }
        val lines = hub.status.value.entries.filter { it.value.link in WANTED }.joinToString("\n") { (id, s) ->
            val state = when (s.link) {
                Link.CONNECTED -> R.string.core_link_connected
                Link.CONNECTING -> R.string.core_link_connecting
                else -> R.string.core_link_reconnecting
            }
            "${names[id].orEmpty()}: ${getString(state)}"
        }
        return lines + "\n" + getString(R.string.core_messages, hub.received)
    }

    private fun show() {
        val text = text()
        if (text == shown) return
        shown = text
        getSystemService(NotificationManager::class.java).notify(ID, notification(text))
    }

    private fun notification(text: String): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, ConnectionService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL).setSmallIcon(android.R.drawable.stat_notify_sync).setContentTitle(getString(R.string.app_name))
            .setContentText(text.replace("\n", " · ")).setStyle(Notification.BigTextStyle().bigText(text)).setContentIntent(open)
            .setOngoing(true).setOnlyAlertOnce(true)
            .addAction(Notification.Action.Builder(null, getString(R.string.core_disconnect_all), stop).build()).build()
    }

    override fun onDestroy() {
        scope.cancel()
        hold(false)
        super.onDestroy()
    }

    private companion object {
        const val STOP = "stop"
        const val CHANNEL = "connections"
        const val ID = 1
    }
}
