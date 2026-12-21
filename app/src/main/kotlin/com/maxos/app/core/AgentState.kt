package com.maxos.app.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

enum class AgentPhase { Idle, Connecting, Listening, Thinking, Speaking, Reconnecting, Ending, Error }

data class PendingConfirmation(val id: String, val question: String)

data class AgentState(
    val phase: AgentPhase = AgentPhase.Idle,
    val acting: Boolean = false,
    val awaitingConfirmation: Boolean = false,
    val screenShare: Boolean = false,
    val camera: Boolean = false,
    val textOnly: Boolean = false,
    val takenOver: Boolean = false,
    val muted: Boolean = false,
    /** 0..1 loudness of whoever is currently audible (mic while listening, speaker while speaking). */
    val level: Float = 0f,
    /** Model captions, newest last. */
    val captions: List<String> = emptyList(),
    val userLine: String = "",
    val error: String? = null,
    val confirmation: PendingConfirmation? = null,
    /** The app being operated right now. */
    val workingIn: String? = null,
    /** A5: the same short "now" line Max sees, for the orb chip. */
    val activity: String? = null
) {
    val ready: Boolean get() = phase == AgentPhase.Listening || phase == AgentPhase.Thinking || phase == AgentPhase.Speaking
    val yieldOnTouch: Boolean get() = ready && !takenOver && !awaitingConfirmation && !camera && (acting || workingIn != null)
    val active: Boolean get() = phase != AgentPhase.Idle && phase != AgentPhase.Error
}

/** Process-wide state shared between the foreground service and the UI. */
object AgentStateHolder {
    private val _state = MutableStateFlow(AgentState())
    val state: StateFlow<AgentState> = _state
    internal val mutable: MutableStateFlow<AgentState> get() = _state

    fun update(block: (AgentState) -> AgentState) = _state.update(block)
    fun reset() {
        _state.value = AgentState()
    }
}
