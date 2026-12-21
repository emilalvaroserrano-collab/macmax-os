package com.maxos.app.access

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LauncherGestureTest {
    @Test fun avoidsSystemGesturesAndReversesDirection() {
        val (right, left) = LauncherGesture.points("home_next", 1000, 2000)
        assertTrue(right.x > left.x && right.x < 900 && left.x > 100)
        assertEquals(left to right, LauncherGesture.points("home_previous", 1000, 2000))
        val (bottom, top) = LauncherGesture.points("app_drawer", 1000, 2000)
        assertTrue(bottom.y > top.y && bottom.y < 1800 && top.y > 200)
        assertEquals(bottom.x, top.x)
    }
}
