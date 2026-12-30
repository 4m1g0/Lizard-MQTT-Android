package org.lizardapps.mqtt.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import org.lizardapps.mqtt.Body
import org.lizardapps.mqtt.Problem
import org.lizardapps.mqtt.Step

enum class Page { TOPICS, LOG, CHART, PUBLISH }

/** What opens over the pages, one on top of another; Back closes the last. */
sealed interface Over {
    /** [id] null: the last message of the topic, following the new ones. */
    data class MessageView(val topic: String, val id: Long? = null) : Over
    /** [profileId] null: a new one. */
    data class ConnectionEditor(val profileId: String?) : Over
    data object Schemas : Over
    data object Rules : Over
    /** [ruleId] null: a new one, with what is given. [nestedPath]: opens with a step more for that bytes field. */
    data class RuleEditor(val ruleId: String? = null, val topic: String = "", val step: Step? = null, val nestedPath: String? = null) : Over
    data object Options : Over
}

data class Draft(val topic: String, val qos: Int = 0, val retain: Boolean = false, val body: Body? = null, val responseTopic: String = "")
data class Series(val profileId: String, val topic: String, val path: String)

/** What the screens share. It lives as long as the process (see MainScreen), so that a rotation loses nothing. */
class UiState {
    /** The connection shown. */
    var profileId by mutableStateOf<String?>(null)
    var page by mutableStateOf(Page.TOPICS)
    val over = mutableStateListOf<Over>()
    /** For the publisher, which takes it and sets it to null. */
    var draft by mutableStateOf<Draft?>(null)
    val chart = mutableStateListOf<Series>()
    /** Topic filter or text that the log takes, and sets to null. */
    var logFilter by mutableStateOf<String?>(null)
    val snacks = MutableSharedFlow<String>(extraBufferCapacity = 8)

    fun open(screen: Over) { if (over.lastOrNull() != screen) over += screen }
    fun back() { over.removeLastOrNull() }
    fun go(target: Page) { over.clear(); page = target }
    fun publish(draft: Draft) { this.draft = draft; go(Page.PUBLISH) }
    fun addToChart(series: Series) { if (series !in chart) chart += series; go(Page.CHART) }
    fun tell(text: String) { snacks.tryEmit(text) }
}

val LocalUi = staticCompositionLocalOf<UiState> { error("no ui state") }

/** Runs an action and shows its problem, if any. */
fun CoroutineScope.attempt(ui: UiState, action: suspend () -> Unit) = launch {
    try { action() } catch (e: Problem) { ui.tell(e.message!!) }
}
