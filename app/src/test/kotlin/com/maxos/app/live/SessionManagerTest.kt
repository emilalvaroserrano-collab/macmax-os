package com.maxos.app.live

import com.maxos.app.agent.ToolCall
import com.maxos.app.agent.ToolResult
import com.maxos.app.agent.Usage
import com.maxos.app.audio.AudioIO
import com.maxos.app.core.AgentPhase
import com.maxos.app.core.AgentState
import com.maxos.app.core.Captioner
import com.maxos.app.core.IdleEnder
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private class FakeAudio : AudioIO {
    override val micFrames = MutableSharedFlow<ByteArray>(extraBufferCapacity = 8)
    override val micLevel: StateFlow<Float> = MutableStateFlow(0.1f)
    override val speakerLevel: StateFlow<Float> = MutableStateFlow(0.9f)
    override var playbackRemainingMs = 0L
    var started = false
    var stopped = false
    var flushes = 0
    val played = mutableListOf<ByteArray>()
    override fun start() {
        started = true
    }
    override fun stop() {
        stopped = true
    }
    override fun play(pcm: ByteArray) {
        played += pcm
    }
    override fun flush() {
        flushes++
    }
}

private class FakeBackend : LiveBackend {
    val flow = MutableSharedFlow<LiveEvent>(extraBufferCapacity = 16)
    override val events = flow
    var connectError: Throwable? = null
    var closed = false
    val sent = mutableListOf<ByteArray>()
    override suspend fun connect() {
        connectError?.let { throw it }
    }
    override fun sendAudio(pcm: ByteArray) {
        sent += pcm
    }
    val texts = mutableListOf<String>()
    val silent = mutableListOf<String>()
    val responses = mutableListOf<Pair<String, String>>()
    override fun sendText(text: String, turnComplete: Boolean) {
        texts += text
        if (!turnComplete) silent += text
    }
    override fun sendImage(jpeg: ByteArray) = Unit
    override fun sendToolResponse(id: String, name: String, response: JsonObject) {
        responses += id to response.getValue("status").jsonPrimitive.content
    }
    override fun close() {
        closed = true
    }
}

private class FakeTools : SessionTools {
    val log = mutableListOf<String>()
    override suspend fun execute(call: ToolCall) = ToolResult.done("ok").also { log += "run ${call.name}" }
    override fun cancel(ids: List<String>) {
        log += "cancel $ids"
    }
    override fun cancelActing() {
        log += "cancel acting"
    }
    override fun onUserSaid(text: String) {
        log += "said $text"
    }
    override fun onUsage(usage: Usage) = Unit
    override var busy = false
    override val lastTask: String? = "text Kim"
}

@OptIn(ExperimentalCoroutinesApi::class)
class SessionManagerTest {
    private val backend = FakeBackend()
    private val audio = FakeAudio()
    private val tools = FakeTools()
    private val state = MutableStateFlow(AgentState())
    private var endedWith: String? = "unset"
    private var endedCount = 0

    private fun TestScope.manager(): SessionManager {
        val clock = { currentTime }
        return SessionManager(
            backend,
            audio,
            state,
            Captioner(clock),
            IdleEnder(clock, timeoutMs = 120_000),
            scope = backgroundScope,
            tools = tools,
            onEnded = {
                endedWith = it
                endedCount++
            }
        )
    }

    @Test fun textStartsWithoutAudioAndCanSwitchToVoice() = runTest(UnconfinedTestDispatcher()) {
        val m = manager()
        m.start("  Open Settings  ")
        assertTrue(state.value.textOnly)
        assertFalse(audio.started)
        assertEquals(listOf("Open Settings"), backend.texts)
        backend.flow.emit(LiveEvent.AudioChunk(byteArrayOf(1)))
        backend.flow.emit(LiveEvent.OutputTranscript("Here you go."))
        backend.flow.emit(LiveEvent.TurnComplete)
        audio.micFrames.emit(byteArrayOf(2))
        assertTrue(backend.sent.isEmpty())
        assertTrue(audio.played.isEmpty())
        assertEquals(listOf("Here you go."), state.value.captions)
        m.enableVoice()
        assertFalse(state.value.textOnly)
        assertTrue(audio.started)
        audio.micFrames.emit(byteArrayOf(3))
        assertEquals(1, backend.sent.size)
        m.useText()
        assertTrue(audio.stopped)
        assertTrue(state.value.textOnly)
        assertFalse(backend.closed)
        audio.micFrames.emit(byteArrayOf(4))
        assertEquals(1, backend.sent.size)
        m.submit("Show me where")
        assertEquals("Show me where", backend.texts.last())
    }

    @Test fun takeoverRejectsLateActionsAndKeepsAudioQuietUntilResumed() = runTest(UnconfinedTestDispatcher()) {
        val m = manager()
        m.start()
        m.takeOver()
        assertTrue(state.value.takenOver)
        assertEquals(1, audio.flushes)
        audio.micFrames.emit(byteArrayOf(1))
        backend.flow.emit(LiveEvent.AudioChunk(byteArrayOf(2)))
        val calls = LiveEvent.ToolCalls(listOf(ToolCall("late", "tap", JsonObject(emptyMap()))))
        backend.flow.emit(calls)
        assertEquals(listOf("late" to "cancelled"), backend.responses)
        assertEquals(listOf("cancel acting"), tools.log)
        assertTrue(backend.sent.isEmpty())
        assertTrue(audio.played.isEmpty())
        m.resume()
        assertFalse(state.value.takenOver)
        backend.flow.emit(calls)
        assertEquals("run tap", tools.log.last())
    }

    @Test fun replayedCallIsNotDispatchedTwice() = runTest(UnconfinedTestDispatcher()) {
        val m = manager()
        m.start()
        val event = LiveEvent.ToolCalls(listOf(ToolCall("fc_same", "tap", JsonObject(emptyMap()))))
        backend.flow.emit(event)
        backend.flow.emit(event)
        assertEquals(listOf("run tap"), tools.log)
        assertEquals("blocked", backend.responses.last().second)
        m.stop()
    }

    @Test fun onlyActiveWorkYieldsToOutsideTouch() {
        val working = AgentState(phase = AgentPhase.Listening, acting = true)
        assertTrue(working.yieldOnTouch)
        assertFalse(working.copy(awaitingConfirmation = true).yieldOnTouch)
        assertFalse(working.copy(takenOver = true).yieldOnTouch)
        assertFalse(working.copy(acting = false).yieldOnTouch)
        assertTrue(working.copy(acting = false, workingIn = "Settings").yieldOnTouch)
    }

    @Test fun typingSteersWithoutForgingSpokenApproval() = runTest(UnconfinedTestDispatcher()) {
        val m = manager()
        m.start()
        m.submit("  ")
        assertTrue(backend.texts.isEmpty())
        m.submit("yes")
        assertEquals(listOf("cancel acting"), tools.log)
        assertEquals("yes", state.value.userLine)
        m.takeOver()
        m.submit("Search for jazz instead")
        assertFalse(state.value.takenOver)
        assertEquals("Search for jazz instead", backend.texts.last())
        m.stop()
        m.submit("too late")
        assertEquals(2, backend.texts.size)
    }

    @Test fun idleTextSessionClosesWithoutRequestingSpeech() = runTest(UnconfinedTestDispatcher()) {
        manager().start("Hello")
        advanceTimeBy(122_000)
        assertTrue(backend.closed)
        assertEquals(listOf("Hello"), backend.texts)
    }

    @Test fun connectsThenListens() = runTest(UnconfinedTestDispatcher()) {
        manager().start()
        assertEquals(AgentPhase.Listening, state.value.phase)
        assertTrue(audio.started)
    }

    @Test fun connectFailureEndsWithError() = runTest(UnconfinedTestDispatcher()) {
        backend.connectError = RuntimeException("boom")
        manager().start()
        assertEquals(AgentPhase.Error, state.value.phase)
        assertEquals("boom", state.value.error)
        assertEquals("boom", endedWith)
        assertFalse(audio.started)
    }

    @Test fun micFramesForwardedUnlessMuted() = runTest(UnconfinedTestDispatcher()) {
        val m = manager()
        m.start()
        audio.micFrames.emit(byteArrayOf(1, 2))
        m.setMuted(true)
        audio.micFrames.emit(byteArrayOf(3, 4))
        assertEquals(1, backend.sent.size)
    }

    @Test fun modelAudioSpeaksAndInterruptFlushesPlayback() = runTest(UnconfinedTestDispatcher()) {
        manager().start()
        backend.flow.emit(LiveEvent.AudioChunk(byteArrayOf(9, 9)))
        assertEquals(AgentPhase.Speaking, state.value.phase)
        assertEquals(1, audio.played.size)
        backend.flow.emit(LiveEvent.Interrupted)
        assertEquals(1, audio.flushes)
        assertEquals(AgentPhase.Listening, state.value.phase)
    }

    @Test fun transcriptsFeedCaptionsAndTurnCompleteClearsUserLine() = runTest(UnconfinedTestDispatcher()) {
        manager().start()
        backend.flow.emit(LiveEvent.InputTranscript("open wifi"))
        assertEquals(AgentPhase.Thinking, state.value.phase)
        assertEquals("open wifi", state.value.userLine)
        backend.flow.emit(LiveEvent.OutputTranscript("Sure."))
        assertEquals(listOf("Sure."), state.value.captions)
        backend.flow.emit(LiveEvent.TurnComplete)
        assertEquals(AgentPhase.Listening, state.value.phase)
    }

    @Test fun errorCloseEndsSessionAndStopsAudio() = runTest(UnconfinedTestDispatcher()) {
        manager().start()
        backend.flow.emit(LiveEvent.Closed("socket dropped", error = true))
        assertEquals("socket dropped", endedWith)
        assertTrue(audio.stopped)
        assertTrue(backend.closed)
        assertEquals(AgentPhase.Error, state.value.phase)
    }

    @Test fun endsAfterIdleTimeout() = runTest(UnconfinedTestDispatcher()) {
        manager().start()
        advanceTimeBy(130_000)
        runCurrent()
        assertNull(endedWith)
        assertTrue(backend.texts.single().contains("goodbye"))
        assertEquals(AgentPhase.Idle, state.value.phase)
        assertTrue(audio.stopped)
    }

    @Test fun userStopEndsOnce() = runTest(UnconfinedTestDispatcher()) {
        val m = manager()
        m.start()
        m.stop()
        m.stop()
        assertEquals(1, endedCount)
        assertNull(endedWith)
        assertEquals(AgentPhase.Idle, state.value.phase)
    }

    @Test fun everyToolCallGetsOneResponseAfterTheUsersWords() = runTest(UnconfinedTestDispatcher()) {
        manager().start()
        backend.flow.emit(LiveEvent.InputTranscript("oo "))
        backend.flow.emit(LiveEvent.InputTranscript("sige"))
        backend.flow.emit(LiveEvent.ToolCalls(listOf(ToolCall("a", "confirm_action", JsonObject(emptyMap())), ToolCall("b", "tap", JsonObject(emptyMap())))))
        assertEquals(listOf("said oo sige", "run confirm_action", "run tap"), tools.log)
        assertEquals(listOf("a" to "done", "b" to "done"), backend.responses)
    }

    @Test fun runningTaskKeepsTheSessionOpen() = runTest(UnconfinedTestDispatcher()) {
        tools.busy = true
        manager().start()
        advanceTimeBy(300_000)
        assertEquals(0, endedCount)
    }

    @Test fun mutedSessionSendsOnlySilence() = runTest(UnconfinedTestDispatcher()) {
        val m = manager()
        m.start()
        m.setMuted(true)
        advanceTimeBy(61_000)
        assertEquals(2, backend.sent.size)
        assertTrue(backend.sent.all { f -> f.all { it == 0.toByte() } })
    }

    @Test fun lostConversationIsExplainedToTheModel() = runTest(UnconfinedTestDispatcher()) {
        manager().start()
        backend.flow.emit(LiveEvent.Reconnecting)
        assertEquals(AgentPhase.Reconnecting, state.value.phase)
        backend.flow.emit(LiveEvent.Reconnected(resumed = false))
        assertEquals(AgentPhase.Listening, state.value.phase)
        assertTrue(backend.texts.single().startsWith("(Max OS update)") && backend.texts.single().contains("text Kim"))
    }

    @Test fun silentUpdatesAreQueuedUntilTheNextRealUpdate() = runTest(UnconfinedTestDispatcher()) {
        val m = manager()
        m.start()
        m.pushSilentUpdate("first")
        m.pushSilentUpdate("second")
        // Fallback: no turnComplete:false turn until real-device proof says it's safe.
        assertTrue(backend.silent.isEmpty())
        m.pushUpdate("task done")
        assertEquals("(Max OS update) task done\nContext: second", backend.texts.last())
        assertTrue(backend.silent.isEmpty())
    }

    @Test fun bargeInCancelsWhatIsRunning() = runTest(UnconfinedTestDispatcher()) {
        val m = manager()
        m.start()
        backend.flow.emit(LiveEvent.Interrupted)
        assertEquals(listOf("cancel acting"), tools.log)
    }
}
