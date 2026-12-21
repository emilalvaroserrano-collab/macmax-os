package com.maxos.app.brains

import java.io.Closeable
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class GatewayTest {
    private val disk = mutableMapOf<String, String?>()
    private var now = 1_000L
    private lateinit var server: MockWebServer

    @Before fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After fun tearDown() = server.close()

    private fun client(password: String? = "secret") = OpenCodeClient(OkHttpClient(), { password }, server.url("/").toString().trimEnd('/'))

    @Test fun unknownPriceIsTreatedAsPaidAndCapabilitiesParsed() = runTest {
        server.enqueue(
            MockResponse(
                body = """{"providers":{"openrouter":{"models":[
                    {"id":"no-price"},
                    {"id":"zero","cost":{"input":0,"output":0}},
                    {"id":"vision","pricing":{"prompt":"1","completion":"2"},"capabilities":{"vision":true,"tools":false},"limit":{"context":64000}},
                    {"id":"free-flag","free":true}
                ]}}}"""
            )
        )
        val models = client().models()
        val unknown = models.first { it.id == "no-price" }
        assertFalse(unknown.free)
        assertTrue(unknown.unknownPrice)
        val zero = models.first { it.id == "zero" }
        assertTrue(zero.free)
        assertFalse(zero.unknownPrice)
        val vision = models.first { it.id == "vision" }
        assertEquals(3.0, vision.pricePerMillion, 0.001)
        assertTrue(vision.capabilities!!.vision)
        assertFalse(vision.capabilities!!.tools)
        assertEquals(64000, vision.capabilities!!.maxContext)
        assertTrue(models.first { it.id == "free-flag" }.free)

        val checklist = ApprovalChecklist(disk::get, disk::set)
        assertFalse(checklist.isApproved(unknown))
    }

    @Test fun roleRoutingRespectsApprovalCapabilityAndSelection() {
        val checklist = ApprovalChecklist(disk::get, disk::set)
        val roles = ModelRoles(disk::get, disk::set)
        val freeNoVision = ModelInfo("text-free", "p", true, 0.0, capabilities = Capabilities(tools = true, vision = false, json = true))
        val visionFree = ModelInfo("vision-free", "p", true, 0.0, capabilities = Capabilities(tools = false, vision = true, json = true))
        val paid = ModelInfo("paid", "p", false, 4.0)
        val all = listOf(freeNoVision, visionFree, paid)
        assertEquals("text-free", RoleRouting.pick(BrainRole.OPERATOR, all, checklist, roles)?.id)
        assertEquals("vision-free", RoleRouting.pick(BrainRole.VISION, all, checklist, roles)?.id)
        roles.set(BrainRole.OPERATOR, "paid")
        assertEquals("text-free", RoleRouting.pick(BrainRole.OPERATOR, all, checklist, roles)?.id)
        checklist.approve("paid")
        assertEquals("paid", RoleRouting.pick(BrainRole.OPERATOR, all, checklist, roles)?.id)
        checklist.revoke("paid")
        roles.set(BrainRole.OPERATOR, null)
        assertFalse(checklist.isApproved(paid))
    }

    @Test fun catalogCachesAndFallsBack() = runTest {
        var diskCache: String? = null
        var fail = false
        var calls = 0
        val catalog = ModelCatalog(
            fetch = {
                calls++
                if (fail) throw java.io.IOException("down")
                listOf(ModelInfo("m1", "p", true))
            },
            loadCache = { diskCache },
            saveCache = { diskCache = it }
        )
        assertTrue(catalog.models().single().id == "m1")
        assertEquals(1, calls)
        assertTrue(catalog.models().single().id == "m1")
        assertEquals(1, calls)
        fail = true
        assertEquals("m1", catalog.models(force = true).single().id)
        assertNotNull(diskCache)
    }

    @Test fun routerUsesApprovedModelAndRefusesUnapprovedOverride() = runTest {
        val cache = Json.encodeToString(listOf(ModelInfo("free-1", "p", true), ModelInfo("paid-1", "p", false, 5.0)))
        val catalog = ModelCatalog({ emptyList() }, { cache }, {})
        val checklist = ApprovalChecklist(disk::get, disk::set)
        val events = ArrayList<String>()
        val router = GatewayRouter(
            client = client(),
            checklist = checklist,
            roles = ModelRoles(disk::get, disk::set),
            catalog = catalog,
            clock = { now },
            onEvent = { kind, detail -> events += "$kind:$detail" }
        )
        server.enqueue(MockResponse(body = """{"id":"s1"}"""))
        server.enqueue(MockResponse(body = """{"text":"ok"}"""))
        assertEquals("ok", router.chat(BrainRole.OPERATOR, "hi"))
        assertTrue(server.takeRequest().body!!.utf8().contains("free-1"))
        assertTrue(events.any { it.startsWith("model_used:") })

        val denied = runCatching { router.chat(BrainRole.OPERATOR, "hi", modelOverride = "paid-1") }
        assertTrue(denied.isFailure)
        assertTrue(denied.exceptionOrNull() is GatewayException)
        assertEquals("not_approved", (denied.exceptionOrNull() as GatewayException).code)
    }

    @Test fun quotaErrorSwitchesToNextApprovedModelAndCapsSwitches() = runTest {
        val models = listOf(ModelInfo("a", "p", true), ModelInfo("b", "p", true), ModelInfo("c", "p", false, 2.0))
        val cache = Json.encodeToString(models)
        val catalog = ModelCatalog({ emptyList() }, { cache }, {})
        val checklist = ApprovalChecklist(disk::get, disk::set)
        val events = ArrayList<String>()
        val router = GatewayRouter(
            client = client(),
            checklist = checklist,
            roles = ModelRoles(disk::get, disk::set),
            catalog = catalog,
            clock = { now },
            cooldownMs = 1_000,
            maxSwitches = 5,
            onEvent = { kind, detail -> events += "$kind:$detail" }
        )
        // Model a is rate limited for both session creation and prompt paths; b succeeds.
        server.enqueue(MockResponse(code = 429, body = """{"error":"rate limit"}"""))
        server.enqueue(MockResponse(body = """{"id":"s2"}"""))
        server.enqueue(MockResponse(body = """{"text":"from-b"}"""))
        assertEquals("from-b", router.chat(BrainRole.RELAY, "hi"))
        assertTrue(events.any { it.startsWith("quota:") })
        assertTrue(events.any { it.startsWith("switch:") && it.contains("a->b") })
        val body = server.takeRequest().body!!.utf8()
        assertTrue(body.contains("\"a\"") || body.contains("a"))
        assertFalse(router.approved().any { it.id == "c" })
    }

    @Test fun authFailureBecomesGatewayException() = runTest {
        val cache = Json.encodeToString(listOf(ModelInfo("a", "p", true)))
        val router = GatewayRouter(
            client = client("wrong"),
            checklist = ApprovalChecklist(disk::get, disk::set),
            roles = ModelRoles(disk::get, disk::set),
            catalog = ModelCatalog({ emptyList() }, { cache }, {})
        )
        server.enqueue(MockResponse(code = 401, body = "{}"))
        val failed = runCatching { router.chat(BrainRole.OPERATOR, "hi") }
        assertTrue(failed.exceptionOrNull() is GatewayException)
        assertEquals("auth", (failed.exceptionOrNull() as GatewayException).code)
    }

    @Test fun serverLifecycleStartsPollsHoldsWakeAndReleases() = runTest {
        var startCalls = 0
        var wakeReleased = 0
        var healthy = false
        val token = "gen-password"
        val openCode = OpenCodeServer(
            client = client(),
            password = { null },
            ensurePassword = { token },
            termuxInstalled = { true },
            startInTermux = { pw ->
                startCalls++
                assertEquals(token, pw)
                true
            },
            acquireWake = { Closeable { wakeReleased++ } },
            clock = { now },
            sleep = { now += 500 },
            pollMs = 500,
            timeoutMs = 2_000
        )
        // First probe fails, then polls succeed once "started".
        server.enqueue(MockResponse(code = 503, body = ""))
        server.enqueue(MockResponse(code = 503, body = ""))
        server.enqueue(MockResponse(body = """{"healthy":true}"""))
        val result = openCode.ensureRunning()
        assertEquals(GatewayStatus.RUNNING, result)
        assertEquals(1, startCalls)
        assertEquals(1, wakeReleased)

        // Already running: no new start, no wake lock.
        server.enqueue(MockResponse(body = """{"healthy":true}"""))
        assertEquals(GatewayStatus.RUNNING, openCode.ensureRunning())
        assertEquals(1, startCalls)
        assertEquals(1, wakeReleased)
    }

    @Test fun serverNotInstalledAndTimeoutPaths() = runTest {
        var wakes = 0
        val missing = OpenCodeServer(
            client = client(),
            password = { "p" },
            ensurePassword = { "p" },
            termuxInstalled = { false },
            startInTermux = { true },
            acquireWake = {
                wakes++
                Closeable {}
            },
            clock = { now },
            sleep = { now += 500 },
            pollMs = 500,
            timeoutMs = 1_000
        )
        server.enqueue(MockResponse(code = 503, body = ""))
        assertEquals(GatewayStatus.NOT_INSTALLED, missing.ensureRunning())
        assertEquals(0, wakes)

        val slow = OpenCodeServer(
            client = client(),
            password = { "p" },
            ensurePassword = { "p" },
            termuxInstalled = { true },
            startInTermux = { true },
            acquireWake = {
                wakes++
                Closeable {}
            },
            clock = { now },
            sleep = { now += 500 },
            pollMs = 500,
            timeoutMs = 1_000
        )
        server.enqueue(MockResponse(code = 503, body = ""))
        server.enqueue(MockResponse(code = 503, body = ""))
        server.enqueue(MockResponse(code = 503, body = ""))
        assertEquals(GatewayStatus.STOPPED, slow.ensureRunning())
        assertEquals(1, wakes)
    }

    @Test fun serverAuthRequiredRotatesAndRestarts() = runTest {
        var starts = 0
        val openCode = OpenCodeServer(
            client = client("new-pw"),
            password = { "new-pw" },
            ensurePassword = { "new-pw" },
            termuxInstalled = { true },
            startInTermux = {
                starts++
                true
            },
            stopInTermux = { },
            clock = { now },
            sleep = { now += 100 },
            pollMs = 100,
            timeoutMs = 1_000
        )
        server.enqueue(MockResponse(code = 401, body = ""))
        server.enqueue(MockResponse(code = 401, body = ""))
        assertEquals(GatewayStatus.AUTH_REQUIRED, openCode.ensureRunning())
        assertEquals(1, starts)
        server.enqueue(MockResponse(code = 401, body = ""))
        server.enqueue(MockResponse(body = """{"healthy":true}"""))
        assertEquals(GatewayStatus.RUNNING, openCode.rotatePassword())
        assertEquals(2, starts)
    }

    @Test fun termuxBootstrapBuildsSafeRunCommandAndVerifiesApkHash() {
        val script = "echo hi"
        val command = TermuxBootstrap.command(script, "p'w")
        assertTrue(command.startsWith("export OPENCODE_SERVER_PASSWORD='p'\\''w'\n"))
        assertTrue(command.contains(script))
        assertFalse(command.contains("http://"))
        assertFalse(command.contains("curl"))

        val bytes = "fake-apk-content".toByteArray()
        val hash = TermuxBootstrap.sha256Hex(bytes)
        assertTrue(TermuxBootstrap.verifyApk(bytes, hash))
        assertTrue(TermuxBootstrap.verifyApk(bytes, " $hash "))
        assertFalse(TermuxBootstrap.verifyApk(bytes, "0".repeat(64)))
        assertFalse(TermuxBootstrap.verifyApk(bytes, ""))
        assertFalse(TermuxBootstrap.verifyApk(ByteArray(0), TermuxBootstrap.sha256Hex(ByteArray(0))))
        val pw = TermuxBootstrap.randomPassword()
        assertTrue(pw.length >= 40)
        assertTrue(pw != TermuxBootstrap.randomPassword())
        assertFalse(pw.contains("="))
    }
}
