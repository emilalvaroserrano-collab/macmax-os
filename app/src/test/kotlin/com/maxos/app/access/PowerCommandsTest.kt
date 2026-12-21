package com.maxos.app.access

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PowerCommandsTest {
    @Test fun tapBuildsArgumentList() {
        assertEquals(listOf("input", "tap", "10", "20"), PowerCommands.tap(10, 20))
    }

    @Test fun tapRefusesPointsOutsideTheScreen() {
        assertNull(PowerCommands.tap(-1, 20))
        assertNull(PowerCommands.tap(20001, 20))
        assertNull(PowerCommands.tap(10, -1))
        assertNull(PowerCommands.tap(10, 20001))
    }

    @Test fun swipeBuildsArgumentList() {
        assertEquals(listOf("input", "swipe", "10", "20", "30", "40", "250"), PowerCommands.swipe(10, 20, 30, 40, 250))
    }

    @Test fun swipeRefusesBadTimingOrPoints() {
        assertNull(PowerCommands.swipe(10, 20, 30, 40, 0))
        assertNull(PowerCommands.swipe(10, 20, 30, 40, 5001))
        assertNull(PowerCommands.swipe(-1, 20, 30, 40, 250))
        assertNull(PowerCommands.swipe(10, 20001, 30, 40, 250))
        assertNull(PowerCommands.swipe(10, 20, 20001, 40, 250))
    }

    @Test fun dragBuildsArgumentList() {
        assertEquals(listOf("input", "draganddrop", "10", "20", "30", "40", "500"), PowerCommands.drag(10, 20, 30, 40, 500))
    }

    @Test fun dragAcceptsOtherValidTiming() {
        assertEquals(listOf("input", "draganddrop", "10", "20", "30", "40", "600"), PowerCommands.drag(10, 20, 30, 40, 600))
        assertEquals(listOf("input", "draganddrop", "10", "20", "30", "40", "3000"), PowerCommands.drag(10, 20, 30, 40, 3000))
    }

    @Test fun dragRefusesBadTimingOrPoints() {
        assertNull(PowerCommands.drag(10, 20, 30, 40, 0))
        assertNull(PowerCommands.drag(10, 20, 30, 40, 5001))
        assertNull(PowerCommands.drag(-1, 20, 30, 40, 500))
        assertNull(PowerCommands.drag(10, 20001, 30, 40, 500))
    }

    @Test fun textReplacesSpacesWithPercentS() {
        assertEquals(listOf("input", "text", "hello%sworld"), PowerCommands.text("hello world"))
    }

    @Test fun textKeepsTextWithoutSpaces() {
        assertEquals(listOf("input", "text", "abc"), PowerCommands.text("abc"))
    }

    @Test fun textRefusesEmptyText() {
        assertNull(PowerCommands.text(""))
    }

    @Test fun textRefusesLongText() {
        assertNull(PowerCommands.text("a".repeat(1001)))
    }

    @Test fun textRefusesNewline() {
        assertNull(PowerCommands.text("line\nbreak"))
    }

    @Test fun textRefusesEmoji() {
        assertNull(PowerCommands.text("hi 😀"))
    }

    @Test fun textRefusesCharacterOutsidePrintableRange() {
        assertNull(PowerCommands.text("a\tb"))
    }

    @Test fun textRefusesPercentToken() {
        assertNull(PowerCommands.text("50%s"))
    }

    @Test fun textRefusesLeadingDash() {
        assertNull(PowerCommands.text("-hello"))
    }

    @Test fun textKeepsALonePercent() {
        assertEquals(listOf("input", "text", "%"), PowerCommands.text("%"))
    }

    @Test fun keyMapsKnownNames() {
        assertEquals(listOf("input", "keyevent", "ENTER"), PowerCommands.key("enter"))
        assertEquals(listOf("input", "keyevent", "DEL"), PowerCommands.key("backspace"))
        assertEquals(listOf("input", "keyevent", "TAB"), PowerCommands.key("tab"))
        assertEquals(listOf("input", "keyevent", "BACK"), PowerCommands.key("back"))
        assertEquals(listOf("input", "keyevent", "HOME"), PowerCommands.key("home"))
    }

    @Test fun keyRefusesUnknownName() {
        assertNull(PowerCommands.key("foo"))
    }

    @Test fun keyRefusesEmptyName() {
        assertNull(PowerCommands.key(""))
    }
}
