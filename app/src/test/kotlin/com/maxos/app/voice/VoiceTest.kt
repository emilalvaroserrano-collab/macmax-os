package com.maxos.app.voice

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.maxos.app.live.LiveConfig
import com.maxos.app.live.WireCodec
import com.maxos.app.live.systemInstruction
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class VoiceTest {
    @get:Rule val tmp = TemporaryFolder()

    private val expected = mapOf(
        "Zeus" to ("Algenib" to "Grounded big-brother energy."),
        "Achilles" to ("Fenrir" to "Hype teammate."),
        "Morpheus" to ("Enceladus" to "Late-night calm."),
        "Kiara" to ("Leda" to "Bright, playful best friend."),
        "Sapphire" to ("Sulafat" to "Smooth and thoughtful.")
    )

    @Test
    fun eachVoiceSendsItsOwnVoiceIdAndPersona() {
        assertEquals(expected.keys, Voice.entries.map { it.displayName }.toSet())
        Voice.entries.forEach { v ->
            val (id, persona) = expected.getValue(v.displayName)
            val text = systemInstruction(v, com.maxos.app.storage.ControlMode.APPROVAL.instruction, "Max notes:\n[1] Kim is my wife")
            val setup = WireCodec.setup(LiveConfig(voices = v.providerVoiceIds, systemInstruction = text, functionDeclarations = JsonArray(emptyList())), null)
            assertTrue(setup, "\"voiceName\":\"$id\"" in setup)
            assertTrue(text.startsWith("You are ${v.displayName}, the voice of Max OS"))
            assertTrue(persona in text)
            expected.filterKeys { it != v.displayName }.values.forEach { assertFalse(it.second in text) }
            assertTrue(text.indexOf("Stay crisp") < text.indexOf(persona) && text.indexOf(persona) < text.indexOf("Max notes:\n"))
            assertFalse("{NAME}" in text)
        }
    }

    @Test
    fun kiaraIsTheDefaultAndTheChoiceIsKept() = runTest {
        val store = VoiceStore(PreferenceDataStoreFactory.create(scope = backgroundScope) { File(tmp.root, "v.preferences_pb") })
        assertEquals(Voice.KIARA, store.selected.first())
        store.select(Voice.ZEUS)
        assertEquals(Voice.ZEUS, store.selected.first())
    }

    @Test
    fun aRunningSessionKeepsItsVoice() = runTest {
        val store = VoiceStore(PreferenceDataStoreFactory.create(scope = backgroundScope) { File(tmp.root, "w.preferences_pb") })
        VoiceStore.inSession.value = Voice.KIARA
        store.select(Voice.ZEUS)
        assertEquals(Voice.KIARA, store.current.first())
        VoiceStore.inSession.value = null
        assertEquals(Voice.ZEUS, store.current.first())
    }
}
