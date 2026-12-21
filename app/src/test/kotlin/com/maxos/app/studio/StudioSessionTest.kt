package com.maxos.app.studio

import com.maxos.app.studio.office.StudioPicture
import java.nio.file.Files
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StudioSessionTest {
    private val dir = Files.createTempDirectory("studio").toFile()
    private val assets = FileAssets(dir.resolve("assets"))
    private val session = StudioSession(assets)
    private val renders = ArrayList<StudioRender>()

    init {
        session.listener = { renders += it }
    }

    private fun obj(s: String) = Json.parseToJsonElement(s) as JsonObject

    @Test fun drawAssignsIdsAndAnimatesOnlyEdits() {
        assertNull(session.draw(obj("""{"elements":[{"type":"circle","x":1,"y":1,"r":5},{"id":"sky","type":"rect","x":0,"y":0,"w":10,"h":10}]}""")))
        val first = renders.last()
        assertTrue(first.animate)
        assertNull(first.changed)
        assertEquals(listOf("e1", "sky"), first.spec["elements"]!!.jsonArray.map { it.jsonObject["id"]!!.jsonPrimitive.content })
        val edit = session.edit(Json.parseToJsonElement("""[{"op":"recolor","id":"e1","fill":"#FF0000"}]""") as JsonArray)
        assertNull(edit.error)
        assertEquals(setOf("e1"), renders.last().changed)
        assertTrue(session.undo())
        assertFalse(renders.last().animate)
        assertEquals(null, session.current!!.spec["elements"]!!.jsonArray[0].jsonObject["fill"])
        assertTrue(session.redo())
        assertEquals("#FF0000", session.current!!.spec["elements"]!!.jsonArray[0].jsonObject["fill"]!!.jsonPrimitive.content)
    }

    @Test fun badSpecsNeverReachTheRenderer() {
        assertNotNull(session.draw(obj("""{"elements":[{"type":"rect","onload":"x"}]}""")))
        assertNotNull(session.scene(obj("""{"objects":[{"shape":"box","script":"x"}]}""")))
        assertNotNull(session.doc("doc", "T", obj("""{"blocks":[{"type":"script","text":"x"}]}""")))
        assertTrue(renders.isEmpty())
        assertEquals("Nothing is open in Studio yet.", session.edit(JsonArray(emptyList())).error)
    }

    @Test fun sheetsCarryComputedValuesAndDocsCarryTheirImages() {
        val pic = OfficeWritersTest.tinyPng(2, 2)
        val id = assets.put(pic, "image/png")
        assertNull(session.doc("doc", "Report", obj("""{"blocks":[{"type":"image","image_ref":"$id"},{"type":"image","image_ref":"missing"}]}""")))
        val images = renders.last().spec["images"]!!.jsonObject
        assertTrue(images[id]!!.jsonPrimitive.content.startsWith("data:image/png;base64,"))
        assertNull(images["missing"])
        assertNull(session.doc("sheet", "Budget", obj("""{"sheets":[{"name":"S","cells":{"A1":"2","A2":"=A1*21"},"number_formats":{"A2":"#,##0.00"}}]}""")))
        val cell = renders.last().spec["sheets"]!!.jsonArray[0].jsonObject["cells"]!!.jsonObject["A2"]!!.jsonObject
        assertEquals("=A1*21", cell["raw"]!!.jsonPrimitive.content)
        assertEquals("42.00", cell["show"]!!.jsonPrimitive.content)
    }

    @Test fun imagesAndEditLast() {
        assertNull(session.lastImage())
        session.imagining("a cat", "1:1")
        assertEquals("imagining", renders.last().spec["phase"]!!.jsonPrimitive.content)
        assertNull(session.current)
        val id = assets.put(OfficeWritersTest.tinyPng(3, 3), "image/png")
        assertNull(session.image(id, "cat", "1:1", ai = true))
        assertEquals("ready", renders.last().spec["phase"]!!.jsonPrimitive.content)
        assertEquals(id, session.lastImage()!!.first)
        assertEquals("To change a picture, call studio_image with edit_last.", session.edit(JsonArray(emptyList())).error)
        assertNotNull(session.image("img-gone", "x", null, ai = true))
    }

    @Test fun clearIsUndoableAndLibraryFindsByTitle() {
        session.draw(obj("""{"elements":[{"type":"circle","x":1,"y":1,"r":5}]}"""))
        assertNull(session.clear())
        assertEquals(0, session.current!!.spec["elements"]!!.jsonArray.size)
        assertTrue(session.undo())
        assertEquals(1, session.current!!.spec["elements"]!!.jsonArray.size)

        val lib = JsonFileLibrary(dir.resolve("lib"))
        lib.save(StudioDoc("doc", "Client Proposal", obj("""{"blocks":[]}""")))
        lib.save(StudioDoc("sheet", "../../etc/passwd", obj("""{"sheets":[{"name":"S","cells":{}}]}""")))
        assertEquals("Client Proposal", lib.find("client proposal")!!.title)
        assertEquals("Client Proposal", lib.find("proposal")!!.title)
        assertNull(lib.find("budget"))
        assertTrue(dir.resolve("lib").listFiles()!!.all { it.name.matches(Regex("[0-9a-f]{24}\\.json")) })
        assertNull(session.load(lib.find("proposal")!!))
        assertEquals("doc", session.current!!.kind)
    }

    @Test fun assetsRefuseStrangeIds() {
        assertNull(assets.get("../secret"))
        val id = assets.put(OfficeWritersTest.tinyPng(1, 1), "image/png")
        assertTrue(StudioValidator.ID.matches(id))
        val p: StudioPicture = assets.get(id)!!
        assertEquals(1, p.width)
    }
}
