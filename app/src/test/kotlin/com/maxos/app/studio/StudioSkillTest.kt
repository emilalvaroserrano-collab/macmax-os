package com.maxos.app.studio

import com.maxos.app.agent.ToolResult
import com.maxos.app.agent.ToolStatus
import com.maxos.app.skills.Step
import java.nio.file.Files
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StudioSkillTest {
    private val dir = Files.createTempDirectory("studio-skill").toFile()
    private val assets = FileAssets(dir.resolve("assets"))
    private val session = StudioSession(assets)
    private val library = JsonFileLibrary(dir.resolve("lib"))
    private val platform = FakePlatform()
    private val sent = ArrayList<ByteArray>()

    private class FakePlatform : StudioPlatform {
        var opened = 0
        var snapshot: ByteArray? = byteArrayOf(9, 9)
        val saved = ArrayList<StudioFile>()
        val shared = ArrayList<StudioFile>()
        override fun open() {
            opened++
        }
        override suspend fun snapshot(size: Int, jpeg: Boolean) = snapshot
        override suspend fun exportGlb(): ByteArray? = byteArrayOf(0x67, 0x6C, 0x54, 0x46)
        override suspend fun save(file: StudioFile): String? = "Documents/Max Studio".also { saved += file }
        override suspend fun share(file: StudioFile): Boolean = shared.add(file)
    }

    private class FakeMaker(val outcome: ImageOutcome) : ImageMaker {
        override val pricePhp = 2.5f
        val requests = ArrayList<ImageRequest>()
        override suspend fun make(request: ImageRequest): ImageOutcome = outcome.also { requests += request }
    }

    private class Budget(var ok: Boolean = true) : StudioBudget {
        var spent = 0f
        override fun allowed() = ok
        override fun spend(php: Float) {
            spent += php
        }
    }

    private fun skill(maker: ImageMaker? = null, budget: StudioBudget? = null, drive: StudioDrive? = null) = StudioSkill(session, library, assets, StudioExport(assets::get), platform, maker, budget, drive, sendImage = { sent += it }, note = {})

    private suspend fun StudioSkill.run(tool: String, args: String = "{}"): ToolResult = when (val s = prepare(tool, Json.parseToJsonElement(args) as JsonObject) { false }) {
        is Step.Result -> s.result
        is Step.Run -> s.run()
        is Step.Ask -> s.run()
    }

    @Test fun drawOpensStudioAndLookSendsOneSnapshot() = runTest {
        val s = skill()
        val r = s.run("studio_draw", """{"elements":[{"type":"circle","x":500,"y":500,"r":100}]}""")
        assertEquals(ToolStatus.DONE, r.status)
        assertTrue(r.summary.contains("studio_look"))
        assertEquals(1, platform.opened)
        assertEquals("[\"e1\"]", r.data!!["ids"].toString())
        assertEquals(ToolStatus.DONE, s.run("studio_look").status)
        assertEquals(1, sent.size)
        platform.snapshot = null
        assertEquals(ToolStatus.FAILED, s.run("studio_look").status)
    }

    @Test fun badSpecsFailWithoutOpeningStudio() = runTest {
        val r = skill().run("studio_draw", """{"elements":[{"type":"rect","w":1,"h":1,"onclick":"x"}]}""")
        assertEquals(ToolStatus.FAILED, r.status)
        assertEquals(0, platform.opened)
        assertEquals(ToolStatus.FAILED, skill().run("studio_look").status)
    }

    @Test fun imagesRespectTheCapAndAreTaggedAndPaidFor() = runTest {
        val png = OfficeWritersTest.tinyPng(2, 2)
        val maker = FakeMaker(ImageOutcome.Made(png, "image/png", "m"))
        val budget = Budget(ok = false)
        assertEquals(ToolStatus.FAILED, skill(maker, budget).run("studio_image", """{"prompt":"cat"}""").status)
        assertTrue(maker.requests.isEmpty())
        budget.ok = true
        val r = skill(maker, budget).run("studio_image", """{"prompt":"cat astronaut","aspect":"16:9","style":"watercolor"}""")
        assertEquals(ToolStatus.DONE, r.status)
        assertTrue(r.summary.contains("AI-made"))
        assertEquals(2.5f, budget.spent)
        val id = r.data!!["asset"]!!.jsonPrimitive.content
        assertTrue(String(assets.get(id)!!.bytes, Charsets.ISO_8859_1).contains("Made with AI"))
        assertEquals(ToolStatus.DONE, skill(maker, budget).run("studio_image", """{"prompt":"add a hat","edit_last":true}""").status)
        assertTrue(maker.requests.last().previous != null)
    }

    @Test fun refusalsAreReportedNotRetried() = runTest {
        val maker = FakeMaker(ImageOutcome.Refused("safety"))
        val r = skill(maker).run("studio_image", """{"prompt":"x"}""")
        assertEquals(ToolStatus.FAILED, r.status)
        assertTrue(r.summary.contains("refused"))
        assertEquals(1, maker.requests.size)
        assertEquals(ToolStatus.FAILED, skill(maker).run("studio_image", """{"prompt":"x","edit_last":true}""").status)
    }

    @Test fun docsExportToDeviceOrDriveAndReopen() = runTest {
        var uploaded: Pair<StudioFile, String?>? = null
        val s = skill(drive = { f, type -> "https://drive.example/1".also { uploaded = f to type } })
        assertEquals(ToolStatus.DONE, s.run("doc_create", """{"kind":"doc","title":"Client Proposal","content":{"blocks":[{"type":"paragraph","text":"Hi"}]}}""").status)
        assertEquals(ToolStatus.FAILED, s.run("doc_export", """{"format":"xlsx"}""").status)
        val saved = s.run("doc_export", """{"format":"docx"}""")
        assertEquals(ToolStatus.DONE, saved.status)
        assertTrue(platform.saved.single().name.startsWith("Client Proposal "))
        assertEquals(StudioFile.Place.DOCUMENTS, platform.saved.single().place)
        val drive = s.run("doc_export", """{"format":"docx","to":"drive"}""")
        assertTrue(drive.summary.contains("Google Doc"))
        assertEquals("application/vnd.google-apps.document", uploaded!!.second)
        assertEquals(ToolStatus.DONE, s.run("studio_clear").status)
        assertEquals(ToolStatus.DONE, s.run("doc_open", """{"name":"proposal"}""").status)
        assertEquals("Client Proposal", session.current!!.title)
        assertEquals(ToolStatus.FAILED, s.run("doc_open", """{"name":"nothing"}""").status)
    }

    @Test fun saveAndShareVisuals() = runTest {
        val s = skill()
        s.run("studio_scene3d", """{"objects":[{"shape":"box"}]}""")
        assertEquals(ToolStatus.DONE, s.run("studio_save", """{"format":"glb"}""").status)
        assertEquals(StudioFile.Place.DOWNLOADS, platform.saved.last().place)
        assertEquals(ToolStatus.FAILED, s.run("studio_save", """{"format":"svg"}""").status)
        s.run("studio_draw", """{"elements":[{"type":"circle","x":5,"y":5,"r":1}]}""")
        val png = s.run("studio_save", """{"format":"png"}""")
        assertTrue(png.data!!["asset"] != null)
        assertEquals(ToolStatus.DONE, s.run("studio_share", """{"format":"svg"}""").status)
        assertTrue(String(platform.shared.single().bytes).contains("<circle"))
        assertEquals(ToolStatus.DONE, s.run("studio_undo").status)
    }
}
