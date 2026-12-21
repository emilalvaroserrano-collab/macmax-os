package com.maxos.app.skills

import com.maxos.app.access.Shot
import com.maxos.app.agent.ToolResult
import com.maxos.app.agent.str
import com.maxos.app.core.AgentState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject

/** Where the camera page sends its pictures. Null when no session is running. */
object CameraFeed {
    @Volatile
    var sink: ((ByteArray) -> Unit)? = null
}

/**
 * Live pictures for the model: the camera, or the screen. Only on request, with a visible sign, and
 * for at most [MAX_MS]. Screens that [shoot] refuses for privacy are skipped.
 */
class WatchSkill(
    private val scope: CoroutineScope,
    private val state: MutableStateFlow<AgentState>,
    private val shoot: suspend () -> Shot,
    private val send: (ByteArray) -> Unit,
    private val tell: (String) -> Unit,
    private val openCamera: () -> Boolean,
    private val canSeeScreen: () -> Boolean
) : Skill {
    override val tools = setOf("watch")
    private var job: Job? = null
    val watching get() = state.value.camera || state.value.screenShare

    override suspend fun prepare(tool: String, args: JsonObject, userSaid: (String) -> Boolean): Step {
        val source = args.str("source")
        if (source != "camera" && source != "screen") return start("off")
        if ((source == "screen" && state.value.screenShare) || (source == "camera" && state.value.camera)) {
            return Step.Result(ToolResult.done("Already sharing the $source."))
        }
        return Step.Ask("Share your $source with Max for up to five minutes?") {
            start(source).result
        }
    }

    fun start(source: String?): Step.Result = when (source) {
        "camera" -> {
            stop()
            if (openCamera()) {
                state.update { it.copy(camera = true) }
                limit()
                Step.Result(ToolResult.done("The camera page is open. Pictures arrive once a second; wait for one before describing anything."))
            } else {
                failed("Android wouldn't let me open the camera from here. Ask the user to open Max OS and tap Camera.")
            }
        }

        "screen" -> {
            stop()
            if (canSeeScreen()) {
                state.update { it.copy(screenShare = true) }
                job = scope.launch {
                    withTimeoutOrNull(MAX_MS) { share() }
                    if (state.value.screenShare) timeUp()
                }
                Step.Result(ToolResult.done("Now watching the screen. A new picture arrives when it changes. Private screens are skipped."))
            } else {
                failed("Phone control is off, so I can't see the screen.")
            }
        }

        else -> {
            stop()
            Step.Result(ToolResult.done("Stopped watching."))
        }
    }

    fun stop() {
        job?.cancel()
        job = null
        state.update { it.copy(camera = false, screenShare = false) }
    }

    private fun limit() {
        job = scope.launch {
            delay(MAX_MS)
            timeUp()
        }
    }

    private suspend fun share() {
        var last = 0
        var lastOcr = ""
        var hidden = false
        while (state.value.screenShare) {
            if (!canSeeScreen()) {
                state.update { it.copy(screenShare = false) }
                tell("Screen sharing stopped because the screen is no longer available.")
                return
            }
            when (val s = shoot()) {
                is Shot.Taken -> {
                    currentCoroutineContext().ensureActive()
                    if (!state.value.screenShare || !canSeeScreen()) {
                        state.update { it.copy(screenShare = false) }
                        return
                    }
                    hidden = false
                    val now = s.jpeg.contentHashCode()
                    if (now != last) send(s.jpeg)
                    last = now
                    if (s.ocr.isNotEmpty() && s.ocr != lastOcr) {
                        lastOcr = s.ocr
                        tell("On-screen text now: ${s.ocr.take(300)}")
                    }
                }

                is Shot.Refused -> {
                    if (s.privacy && !hidden) tell("The user is on a private screen, so you can't see it right now. Don't guess what's on it.")
                    hidden = s.privacy
                }
            }
            delay(EVERY_MS)
        }
    }

    private fun timeUp() {
        state.update { it.copy(camera = false, screenShare = false) }
        tell("Watching stopped after five minutes to save battery and cost. Offer to continue if it's still useful.")
    }

    companion object {
        const val EVERY_MS = 2_000L
        const val MAX_MS = 5 * 60_000L
    }
}
