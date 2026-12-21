package com.maxos.app.coworkers

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenFormatterTest {
    private fun node(text: String? = null, vararg kids: UiNode, f: UiNode.() -> UiNode = { this }) = UiNode(packageName = "com.whatsapp", text = text, right = 100, bottom = 50, children = kids.toList()).f()

    @Test fun formatsLikeTheSpec() {
        val r = ScreenFormatter.format(
            node(
                null,
                node("Message") { copy(editable = true, focused = true) },
                node("hunter2") { copy(editable = true, password = true) },
                node(null, node("Send") { copy(clickable = true) })
            ),
            ".HomeActivity"
        )
        assertEquals(
            "APP com.whatsapp/.HomeActivity\nn1 input \"Message\" edit foc\nn2 input edit pwd\nn3 btn \"Send\" clk",
            r.text
        )
    }

    @Test fun dropsInvisibleNoiseAndLongText() {
        val r = ScreenFormatter.format(
            node(null, node("ghost") { copy(visible = false) }, node("12:00") { copy(packageName = "com.android.systemui", viewId = "android:id/status_bar") }, node("x".repeat(200)))
        )
        assertFalse(r.text.contains("ghost") || r.text.contains("12:00"))
        assertEquals(60, r.index.getValue("n1").label.length.coerceAtMost(60))
        assertTrue(r.text.length < 120)
    }

    @Test fun capsAt300() = assertEquals(300, ScreenFormatter.format(node(null, *Array(500) { node("r$it") })).index.size)

    @Test fun canvasAppIsThinNotSecure() {
        val r = ScreenFormatter.format(node())
        assertFalse(r.secure)
        assertTrue(r.text.contains("look_at_screen"))
    }

    @Test fun resolvesIdsTextAndAmbiguity() {
        val i = ScreenFormatter.format(node(null, node("Wi-Fi"), node("Wi-Fi calling"), node("Kim A"), node("Kim B"))).index
        assertEquals("n2", (ScreenFormatter.resolve("N2", i) as Resolution.Found).id)
        assertEquals("n1", (ScreenFormatter.resolve("wi-fi", i) as Resolution.Found).id)
        assertEquals(2, (ScreenFormatter.resolve("kim", i) as Resolution.Ambiguous).candidates.size)
        assertEquals(Resolution.NotFound, ScreenFormatter.resolve("nope", i))
    }

    @Test fun rowAndItsOwnTextAreOneTarget() {
        val r = ScreenFormatter.format(node(null, node("Network", node("Network"), node("Wi-Fi, hotspot")) { copy(clickable = true) }))
        assertEquals(2, r.index.size)
        assertEquals("n1", (ScreenFormatter.resolve("Network", r.index) as Resolution.Found).id)
    }

    @Test fun prefersTheTappableMatch() {
        val i = ScreenFormatter.format(node(null, node("Search"), node("Search") { copy(clickable = true) })).index
        assertEquals("n2", (ScreenFormatter.resolve("Search", i) as Resolution.Found).id)
    }
}
