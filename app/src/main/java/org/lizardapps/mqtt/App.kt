package org.lizardapps.mqtt

import android.app.Application
import kotlinx.coroutines.MainScope
import org.lizardapps.mqtt.codec.JsCodec
import org.lizardapps.mqtt.core.RealHub

class App : Application() {
    /** It lives with the process: connections and messages survive the screens. */
    val hub: Hub by lazy { RealHub(this, JsCodec(this), MainScope()) }
}
