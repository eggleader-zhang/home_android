package com.eggleader.home.data

import com.eggleader.home.model.Live
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** A terminal event can precede the HTTP response that supplies our request ID. */
internal class RefreshPhases(private val scope: CoroutineScope) {
    private val recent = linkedMapOf<String, String>()
    private val shown = MutableStateFlow(Phase())
    val current = shown.asStateFlow()
    private var expiry: Job? = null

    @Synchronized
    fun receive(event: Live.Phase) {
        recent.remove(event.id)
        recent[event.id] = event.state
        if (recent.size > 64) recent.remove(recent.keys.first())
        if (shown.value.id == event.id) display(event.id, event.state)
    }

    @Synchronized
    fun follow(id: String) = display(id, recent[id] ?: "已受理")

    private fun display(id: String, state: String) {
        expiry?.cancel()
        shown.value = Phase(id, state)
        if (state in setOf("done", "partial", "failed", "auth_required")) return
        expiry = scope.launch {
            // Leave one heartbeat of grace beyond the server's one-minute replay window.
            delay(75_000)
            synchronized(this@RefreshPhases) {
                if (isActive && shown.value.id == id) shown.value = Phase(id, "结果未知，请核对最新额度")
            }
        }
    }

    @Synchronized
    fun clear() {
        expiry?.cancel()
        recent.clear()
        shown.value = Phase()
    }
}
