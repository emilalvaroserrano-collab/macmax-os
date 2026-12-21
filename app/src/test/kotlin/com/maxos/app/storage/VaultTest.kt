package com.maxos.app.storage

import com.maxos.app.agent.ToolStatus
import com.maxos.app.agent.toStringMap
import com.maxos.app.skills.Step
import com.maxos.app.skills.VaultSkill
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VaultTest {
    private val disk = mutableMapOf<String, String?>()
    private val gate = SheetAuthGate()
    private val box = object : SecretBox {
        override fun seal(plain: String) = "sealed:" + plain.reversed()
        override fun open(sealed: String) = sealed.removePrefix("sealed:").reversed()
    }
    private val vault = Vault(disk::get, disk::set, gate, box) { 1_000 }

    @Test fun valuesRequireAuthenticationAndAreNotInPlainStorage() = runTest {
        assertFalse(vault.saveEntry(VaultEntry("Netflix", "kim@example.com", "netflix.com", "s3cret")))
        gate.confirmed = true
        assertTrue(vault.saveEntry(VaultEntry("Netflix", "kim@example.com", "netflix.com", "s3cret")))
        assertFalse(disk.toString().contains("s3cret"))
        assertEquals(listOf("Netflix"), vault.labels())
        gate.confirmed = true
        assertEquals("s3cret", vault.reveal("netflix"))
        val typed = ArrayList<Pair<String, String>>()
        gate.confirmed = true
        assertTrue(
            vault.fill("Netflix", "n7") { t, v ->
                typed += t to v
                true
            }
        )
        assertEquals(listOf("n7" to "s3cret"), typed)
        gate.confirmed = true
        assertTrue(vault.delete("Netflix"))
        assertNull(vault.reveal("Netflix"))
    }

    @Test fun modelCannotSaveOrReadAValue() = runTest {
        gate.confirmed = true
        val filled = ArrayList<String>()
        val skill = VaultSkill(vault, { _, v ->
            filled += v
            true
        }) { _, _ -> }
        val save = skill.prepare(
            "vault_save",
            buildJsonObject {
                put("label", "Netflix")
                put("value", "s3cret")
            }
        ) { false } as Step.Result
        assertEquals(ToolStatus.BLOCKED, save.result.status)
        val said = skill.prepare(
            "vault_save",
            buildJsonObject {
                put("label", "Netflix")
                put("value", "s3cret")
            }
        ) { true } as Step.Ask
        val saved = said.run()
        assertEquals(ToolStatus.DONE, saved.status)
        assertFalse(saved.summary.contains("s3cret"))
        val list = skill.prepare("vault_list", buildJsonObject { }) { false } as Step.Result
        assertFalse(list.result.data!!.toString().contains("s3cret"))
        gate.confirmed = true
        val fill = skill.prepare(
            "vault_fill",
            buildJsonObject {
                put("label", "Netflix")
                put("target", "n7")
            }
        ) { false } as Step.Ask
        assertEquals(ToolStatus.DONE, fill.run().status)
        assertFalse(fill.run().summary.contains("s3cret"))
        assertEquals(listOf("s3cret"), filled)
    }

    @Test fun importerHandlesQuotesDuplicatesAndMissingColumns() {
        val csv = "name,url,username,password,note\n" +
            "\"Site, Inc\",https://a.com,kim,\"pa,ss\",note\n" +
            "Other,https://a.com,kim,dup,note\n" +
            "Bad,https://b.com,,x,note\n"
        val r = VaultImporter.parse(csv)
        assertEquals(1, r.entries.size)
        assertEquals("pa,ss", r.entries.first().secret)
        assertEquals(1, r.duplicates)
        assertEquals(1, r.skipped)
        assertEquals(0, VaultImporter.parse("foo,bar\na,b").entries.size)
    }
}
