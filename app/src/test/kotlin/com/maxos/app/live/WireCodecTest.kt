package com.maxos.app.live

import com.maxos.app.agent.ToolDeclarations
import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Frames here follow the published API reference; [capturedFramesParse] checks the real ones in docs/wire/. */
class WireCodecTest {
    @Test fun setupCarriesHandleOnlyWhenPresent() {
        val c = LiveConfig(systemInstruction = "hi", functionDeclarations = ToolDeclarations.array)
        fun resumption(h: String?) = Json.parseToJsonElement(WireCodec.setup(c, h)).jsonObject["setup"]!!.jsonObject["sessionResumption"].toString()
        assertEquals("{}", resumption(null))
        assertEquals("""{"handle":"h1"}""", resumption("h1"))
    }

    @Test fun setupDeclaresEveryToolAndItsDescriptionHasNoInstruction() {
        val frame = WireCodec.setup(LiveConfig(systemInstruction = "private words", functionDeclarations = ToolDeclarations.array), null)
        val declared = ToolDeclarations.array.map { it.jsonObject.getValue("name").jsonPrimitive.content }
        assertEquals(declared, WireCodec.toolNames(frame))
        val line = WireCodec.describeSetup(frame)
        assertTrue(line, "type_text" in line && "thinking=MINIMAL" in line && "voice=Leda" in line)
        assertFalse("private words" in line)
    }

    @Test fun parsesServerContent() {
        val f = WireCodec.parse(
            """{"serverContent":{"modelTurn":{"parts":[{"inlineData":{"mimeType":"audio/pcm;rate=24000","data":"AQI="}}]},
               "outputTranscription":{"text":"Hi"},"turnComplete":true}}"""
        )
        assertArrayEquals(byteArrayOf(1, 2), (f.events[0] as LiveEvent.AudioChunk).pcm)
        assertEquals(listOf(LiveEvent.OutputTranscript("Hi"), LiveEvent.TurnComplete), f.events.drop(1))
    }

    @Test fun parsesToolCallsAndCancellation() {
        val call = (WireCodec.parse("""{"toolCall":{"functionCalls":[{"id":"f1","name":"tap","args":{"target":"n1"}},{"id":"f2","name":"read_screen"}]}}""").events.single() as LiveEvent.ToolCalls).calls
        assertEquals(listOf("f1", "f2"), call.map { it.id })
        assertEquals(LiveEvent.ToolCancelled(listOf("f1")), WireCodec.parse("""{"toolCallCancellation":{"ids":["f1"]}}""").events.single())
    }

    @Test fun parsesSessionFrames() {
        assertTrue(WireCodec.parse("""{"setupComplete":{}}""").setupComplete)
        assertTrue(WireCodec.parse("""{"goAway":{"timeLeft":"50s"}}""").goAway)
        assertEquals("h", WireCodec.parse("""{"sessionResumptionUpdate":{"newHandle":"h","resumable":true}}""").newHandle)
        assertNull(WireCodec.parse("""{"sessionResumptionUpdate":{"newHandle":"","resumable":false}}""").newHandle)
    }

    @Test fun parsesUsageByModality() {
        val u = (
            WireCodec.parse(
                """{"usageMetadata":{"promptTokensDetails":[{"modality":"AUDIO","tokenCount":10},{"modality":"TEXT","tokenCount":5}],
               "responseTokensDetails":[{"modality":"AUDIO","tokenCount":7}],"thoughtsTokenCount":3}}"""
            ).events.single() as LiveEvent.UsageUpdate
            ).usage
        assertEquals(listOf(10L, 7L, 5L, 3L), listOf(u.audioInTokens, u.audioOutTokens, u.textInTokens, u.textOutTokens))
    }

    @Test fun capturedFramesParse() {
        fun capture(name: String): String {
            val f = listOf(File("../docs/wire/$name"), File("docs/wire/$name")).firstOrNull { it.exists() }
            assertTrue("missing capture $name", f != null)
            // Captured audio is replaced with a placeholder; put valid base64 back.
            return f!!.readText().replace(Regex("\"<base64[^\"]*\""), "\"AQI=\"")
        }

        val setup = capture("setup.json")
        assertEquals(listOf("get_weather"), WireCodec.toolNames(setup))
        assertTrue(WireCodec.describeSetup(setup), "gemini-live-1" in WireCodec.describeSetup(setup))

        val call = (WireCodec.parse(capture("toolCall.json")).events.single() as LiveEvent.ToolCalls).calls.single()
        assertEquals("get_weather", call.name)
        assertEquals("Manila", call.args["city"]?.jsonPrimitive?.content)
        assertTrue(call.id.isNotEmpty())
        assertTrue(call.id in capture("toolResponse.json"))

        assertTrue(WireCodec.parse(capture("setupComplete.json")).setupComplete)
        assertArrayEquals(byteArrayOf(1, 2), (WireCodec.parse(capture("serverContent.json")).events.single() as LiveEvent.AudioChunk).pcm)
        assertEquals(
            listOf(LiveEvent.TurnComplete),
            WireCodec.parse(capture("serverContent-turnComplete.json")).events.filterIsInstance<LiveEvent.TurnComplete>()
        )
        val audio = Json.parseToJsonElement(capture("realtimeInput.json")).jsonObject["realtimeInput"]!!.jsonObject["audio"]!!.jsonObject
        assertEquals("audio/pcm;rate=16000", audio["mimeType"]?.jsonPrimitive?.content)
    }
}
