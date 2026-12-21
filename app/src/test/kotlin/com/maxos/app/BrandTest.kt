package com.maxos.app

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The app is white-label: only the disclosure and legal texts may name the provider. */
class BrandTest {
    private val main = File("src/main")
    private val provider = Regex("gemini|google|api key|ai studio", RegexOption.IGNORE_CASE)

    @Test
    fun onlyDisclosureStringsNameTheProvider() {
        val named = File(main, "res/values/strings.xml").readLines().filter { provider.containsMatchIn(it) }
            .mapNotNull { Regex("name=\"(\\w+)\"").find(it)?.groupValues?.get(1) }
        assertEquals(setOf("accessibility_description", "disclosure_provider", "disclosure_key"), named.toSet())
    }

    @Test
    fun screensNotificationsAndErrorsDontNameTheProvider() {
        val literal = Regex("\"(?:[^\"\\\\]|\\\\.)*\"")
        val dirs = listOf("ui", "overlay", "service", "core", "audio").map { File(main, "kotlin/com/maxos/app/$it") }
        val bad = dirs.flatMap { d -> d.walk().filter { it.isFile }.toList() }
            .flatMap { f -> literal.findAll(f.readText()).map { it.value }.filter(provider::containsMatchIn).map { "${f.name}: $it" } }
        assertEquals(emptyList<String>(), bad)
        val errors = File(main, "kotlin/com/maxos/app/live/Live1BidiBackend.kt").readLines().filter { "Exception(" in it }
        assertTrue(errors.isNotEmpty() && errors.none(provider::containsMatchIn))
    }
}
