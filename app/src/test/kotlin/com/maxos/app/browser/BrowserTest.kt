package com.maxos.app.browser

import com.maxos.app.agent.ToolStatus
import com.maxos.app.agent.realGuard
import com.maxos.app.agent.toStringMap
import com.maxos.app.core.ActivityTracker
import com.maxos.app.skills.Step
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserTest {
    @Test fun digestDropsHiddenAndInvalidIds() {
        val raw = """{"url":"https://example.com","title":"Hi","text":"hello",
          "elements":[{"id":"w1","tag":"button","label":"Sign in","rect":{"w":10,"h":10}},
          {"id":"n1","tag":"button","label":"bad","rect":{"w":10,"h":10}},
          {"id":"w2","tag":"input","label":"Email","ariaHidden":true,"rect":{"w":10,"h":10}},
          {"id":"w3","tag":"button","label":"Zero","rect":{"w":0,"h":10}}]}"""
        val d = DigestParser.parse(raw)!!
        assertEquals(listOf("w1"), d.elements.map { it.id })
        assertTrue(d.toJson().contains("w1"))
        assertFalse(d.toJson().contains("bad"))
    }

    @Test fun googleSignInAndSensitiveDomains() {
        assertTrue(BrowserRouter.needsGoogleEngine("https://x.com", "Continue with Google"))
        assertTrue(BrowserRouter.needsGoogleEngine("https://accounts.google.com/x", ""))
        assertFalse(BrowserRouter.needsGoogleEngine("https://x.com", "hello"))
        assertTrue(BrowserRouter.isSensitive("https://bank.example.com/login", listOf("bank", "philhealth")))
        assertFalse(BrowserRouter.isSensitive("https://example.com", listOf("bank")))
    }

    @Test fun historyIsBoundedDedupedAndOnlyHttp() {
        val disk = mutableMapOf<String, String?>()
        var now = 100L
        val history = BrowserHistoryStore(disk::get, disk::set, { now }, max = 3)
        history.record("https://a.example", "A")
        now += 1
        history.record("https://b.example", "B")
        now += 1
        history.record("https://a.example", "A2")
        history.record("javascript:alert(1)", "bad")
        now += 1
        history.record("https://c.example", "C")
        now += 1
        history.record("https://d.example", "D")
        val recent = history.recent()
        assertEquals(listOf("https://d.example", "https://c.example", "https://a.example"), recent.map { it.url })
        history.clear()
        assertTrue(history.recent().isEmpty())
    }

    @Test fun sitePrefsRememberAndValidateEngines() {
        val disk = mutableMapOf<String, String?>()
        val prefs = SiteEnginePrefs(disk::get, disk::set)
        prefs.setEngine("Accounts.Example.com", BrowserRouter.CHROME)
        assertEquals(BrowserRouter.CHROME, SiteEnginePrefs(disk::get, disk::set).engineFor("accounts.example.com"))
        prefs.setEngine("evil.example", "javascript")
        assertEquals(null, prefs.engineFor("evil.example"))
        prefs.clear()
        assertEquals(null, prefs.engineFor("accounts.example.com"))
    }

    @Test fun tabsListSwitchAndClose() {
        val tabs = BrowserTabs()
        assertEquals("about:blank", tabs.activeUrl())
        tabs.open("https://a.example")
        tabs.open("https://b.example", newTab = true)
        assertEquals(2, tabs.list().size)
        assertEquals("https://b.example", tabs.activeUrl())
        assertEquals("https://a.example", tabs.switchTo(1))
        assertTrue(tabs.close(2))
        assertFalse(tabs.close())
        repeat(10) { tabs.open("https://x$it.example", newTab = true) }
        assertEquals(5, tabs.list().size)
    }

    @Test fun addressNormalizationSearchesBadSchemes() {
        assertEquals("https://example.com/a", BrowserRouter.normalizeAddress("example.com/a"))
        assertEquals("https://duckduckgo.com/?q=hello%20world", BrowserRouter.normalizeAddress("hello world"))
        assertEquals("https://duckduckgo.com/?q=javascript%3Aalert%281%29", BrowserRouter.normalizeAddress("javascript:alert(1)"))
        assertEquals("about:blank", BrowserRouter.normalizeAddress("  "))
        assertTrue(BrowserRouter.normalizeAddress("what is this").startsWith("https://duckduckgo.com/?q="))
    }

    @Test fun opensInExistingWebEngineWithoutReopeningActivity() = runTest {
        val calls = ArrayList<String>()
        val engine = fakeEngine { calls += it }
        var openedActivity = 0
        val skill = BrowserSkill({ engine }, { _, _ -> openedActivity++ }, listOf("bank"), realGuard())
        val step = skill.prepare("web_open", buildJsonObject { put("url", "https://example.com/a") }) { false }
        assertTrue(step is Step.Result)
        assertEquals(ToolStatus.DONE, (step as Step.Result).result.status)
        assertEquals(listOf("open https://example.com/a"), calls)
        assertEquals(0, openedActivity)
    }

    private fun fakeEngine(onOpen: (String) -> Unit): BrowserEngine = object : BrowserEngine {
        override val engine = "webview"
        override val url = "https://example.com"
        override suspend fun open(target: String): com.maxos.app.agent.ToolResult {
            onOpen("open $target")
            return com.maxos.app.agent.ToolResult.done("Loaded $target.")
        }
        override suspend fun digest() = null
        override suspend fun click(id: String) = true
        override suspend fun type(id: String, text: String, submit: Boolean) = true
        override suspend fun fill(fields: List<Pair<String, String>>, submit: Boolean) = true
        override suspend fun scroll(direction: String) = true
        override suspend fun back() = true
        override suspend fun tabs(action: String, index: Int?) = "1"
        override suspend fun tap(x: Int, y: Int) = true
        override suspend fun drag(a: Int, b: Int, c: Int, d: Int) = true
        override suspend fun keys(keys: List<String>, holdMs: Long) = true
        override suspend fun screenshot() = null
        override suspend fun closeTab(index: Int?) = true
    }

    @Test fun paymentUsesBothApprovalsAndIsBoundToTheOriginalPage() = runTest {
        var title = "Order A"
        var clicked = false
        val engine = object : BrowserEngine by fakeEngine({}) {
            override suspend fun digest() = PageDigest(url, title, "", listOf(WebElement("w1", "button", "Pay now")))
            override suspend fun click(id: String): Boolean {
                clicked = true
                return true
            }
        }
        val skill = BrowserSkill({ engine }, { _, _ -> }, emptyList(), realGuard())
        val held = skill.prepare("web_click", buildJsonObject { put("id", "w1") }) { false } as Step.Ask
        assertTrue(held.approveTap)
        title = "Order B"
        assertEquals(ToolStatus.BLOCKED, held.run().status)
        assertFalse(clicked)
    }

    @Test fun formSubmitIsHeld() = runTest {
        val engine = object : BrowserEngine {
            override val engine = "test"
            override val url = "https://example.com"
            override suspend fun open(target: String) = com.maxos.app.agent.ToolResult.done("ok")
            override suspend fun digest() = PageDigest(url, "t", "text", listOf(WebElement("w1", "input", "Email")))
            override suspend fun click(id: String) = true
            override suspend fun type(id: String, text: String, submit: Boolean) = true
            override suspend fun fill(fields: List<Pair<String, String>>, submit: Boolean) = true
            override suspend fun scroll(direction: String) = true
            override suspend fun back() = true
            override suspend fun tabs(action: String, index: Int?) = "1"
            override suspend fun tap(x: Int, y: Int) = true
            override suspend fun drag(a: Int, b: Int, c: Int, d: Int) = true
            override suspend fun keys(keys: List<String>, holdMs: Long) = true
            override suspend fun screenshot() = null
            override suspend fun closeTab(index: Int?) = true
        }
        val opened = ArrayList<String>()
        val skill = BrowserSkill({ engine }, { url, _ -> opened += url }, listOf("bank"), realGuard(), ActivityTracker { 0 })
        val args = Json.parseToJsonElement("""{"id":"w1","text":"hi","submit":true}""") as JsonObject
        val step = skill.prepare("web_type", args) { false }
        assertTrue(step is Step.Ask)
        val result = (step as Step.Ask).run()
        assertEquals(ToolStatus.DONE, result.status)
        val privateSite = skill.prepare("web_open", buildJsonObject { put("url", "https://bank.ph") }) { false } as Step.Result
        assertEquals(ToolStatus.BLOCKED, privateSite.result.status)
    }
}
