package com.maxos.app.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class LedgerTest {
    @Test fun neverStoresTypedText() {
        val l = Ledger({ 0 })
        l.record("type_text", "done", mapOf("text" to "secret"))
        assertFalse(l.recent().toString().contains("secret"))
    }

    @Test fun keepsTheLast200() {
        val l = Ledger({ 0 })
        repeat(250) { l.record("t$it", "done", emptyMap()) }
        assertEquals(200, l.recent().size)
        assertEquals("t50", l.recent().first().tool)
    }

    @Test fun pricesByModality() = assertEquals(15.0, Usage(audioInTokens = 1_000_000, audioOutTokens = 1_000_000).estimatedCostUsd, 1e-9)
}
