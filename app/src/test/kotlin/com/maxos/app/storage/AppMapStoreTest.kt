package com.maxos.app.storage

import com.maxos.app.agent.ConfirmationBroker
import com.maxos.app.agent.FakePhone
import com.maxos.app.agent.Ledger
import com.maxos.app.agent.ToolCall
import com.maxos.app.agent.ToolRouter
import com.maxos.app.agent.ToolStatus
import com.maxos.app.agent.realGuard
import com.maxos.app.coworkers.ScreenFormatter
import com.maxos.app.coworkers.UiNode
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppMapStoreTest {
    private val disk = mutableMapOf<String, String?>()
    private val maps = AppMapStore(disk::get, disk::set)
    private val pkg = "com.example"
    private val menu = UiNode(text = "Menu", clickable = true, right = 30, bottom = 30)
    private val search = menu.copy(text = "Search")

    private fun screen(vararg nodes: UiNode) = ScreenFormatter.format(UiNode(packageName = pkg, children = nodes.toList()))
    private fun remember(n: UiNode) = screen(n).let { it.copy(mapId = maps.recordScreen(pkg, 1, it)) }

    @Test fun neverLearnsContentPasswordsOrSensitiveApps() {
        val read = screen(menu, menu.copy(text = "Private message"), menu.copy(editable = true, text = "Personal", hint = "Search", viewId = "id/private_account"))
        val first = maps.recordScreen(pkg, 1, read, "Inbox")
        assertEquals(first, maps.recordScreen(pkg, 1, screen(menu, search), "Inbox"))
        assertNotEquals(first, maps.recordScreen(pkg, 1, read, "Archive"))
        assertFalse(disk.toString().contains("Private"))
        assertFalse(disk.toString().contains("Personal"))
        assertFalse(disk.toString().contains("private_account"))
        assertNull(maps.recordScreen(pkg, 1, screen(menu, search.copy(password = true))))
        assertNull(maps.recordScreen(pkg, 1, read.copy(secure = true)))
        assertNull(maps.recordScreen("com.bank", 1, read.copy(packageName = "com.bank")))
        assertNull(maps.recordScreen(pkg, 1, read.copy(packageName = "other")))
        maps.forgetAll()
        assertTrue(maps.known().isEmpty())
        assertNull(maps.map(pkg))
    }

    @Test fun pathsExpireAfterThreeFailuresOrVersionChange() {
        val a = remember(menu).mapId!!
        val b = remember(search).mapId!!
        maps.recordTap(pkg, a, menu, b)
        assertEquals(1, maps.route(pkg, a, "Search")!!.size)
        repeat(3) { maps.recordTap(pkg, a, menu, null) }
        assertNull(maps.route(pkg, a, "Search"))
        maps.recordTap(pkg, a, menu, b)
        maps.recordScreen(pkg, 2, screen(menu))
        assertNull(maps.route(pkg, a, "Search"))
        maps.forget(pkg)
        assertNull(maps.map(pkg))
    }

    @Test fun navigationLearnsFromATapAndRechecksTheGuardOnReplay() = runTest {
        val phone = FakePhone()
        phone.maps = maps
        phone.screen = { if (phone.log.isEmpty()) remember(menu) else remember(search) }
        val clock = { testScheduler.currentTime }
        val router = ToolRouter(phone, realGuard(), ConfirmationBroker(clock), Ledger(clock), backgroundScope)
        suspend fun action(name: String, target: String) = router.execute(ToolCall("id", name, buildJsonObject { put("target", target) }))
        assertEquals(ToolStatus.DONE, action("tap", "n1").status)
        phone.log.clear()
        action("read_screen", "")
        assertEquals(ToolStatus.DONE, action("navigate_app", "Search").status)
        assertEquals(listOf("tap n1"), phone.log)
        phone.log.clear()
        action("read_screen", "")
        phone.labelFor = { if (it == "n1") "Pay" else null }
        assertEquals(ToolStatus.NEEDS_CONFIRMATION, action("navigate_app", "Search").status)
        assertTrue(phone.log.isEmpty())
    }
}
