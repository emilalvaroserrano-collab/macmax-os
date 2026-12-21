package com.maxos.app.studio

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StudioOpsTest {
    private fun obj(s: String) = Json.parseToJsonElement(s) as JsonObject
    private fun ops(s: String) = Json.parseToJsonElement(s) as JsonArray
    private fun JsonObject.el(id: String) = this["elements"]!!.jsonArray.map { it.jsonObject }.first { it["id"]!!.jsonPrimitive.content == id }

    private val drawing = obj(
        """{"background":"#FFFFFF","elements":[
        {"id":"sun","type":"circle","x":800,"y":150,"r":60,"fill":"#FFC000"},
        {"id":"roof","type":"polygon","points":[300,400,500,250,700,400],"fill":"#AA3333"},
        {"id":"hill","type":"path","d":"M0 900 C 300 700, 700 700, 1000 900"}]}"""
    )

    @Test fun drawingEditsTouchOnlyNamedElements() {
        val e = DrawOps.apply(drawing, ops("""[{"op":"move","id":"sun","dx":-100,"dy":20},{"op":"recolor","id":"roof","fill":"#552222"},{"op":"update","id":"sun","r":80}]"""))
        assertNull(e.error)
        val s = e.spec!!
        assertEquals(700.0, s.el("sun")["x"]!!.jsonPrimitive.content.toDouble(), 0.0)
        assertEquals(170.0, s.el("sun")["y"]!!.jsonPrimitive.content.toDouble(), 0.0)
        assertEquals("80", s.el("sun")["r"]!!.jsonPrimitive.content)
        assertEquals("#552222", s.el("roof")["fill"]!!.jsonPrimitive.content)
        assertEquals(setOf("sun", "roof"), e.changed)
        assertEquals(drawing.el("hill"), s.el("hill"))
    }

    @Test fun movesPointsAndPaths() {
        val e = DrawOps.apply(drawing, ops("""[{"op":"move","id":"roof","dx":10,"dy":-5},{"op":"move","id":"hill","x":100,"y":800}]"""))
        assertNull(e.error)
        assertEquals("[310.0,395.0,510.0,245.0,710.0,395.0]", e.spec!!.el("roof")["points"].toString())
        assertEquals("M 100 800 C 400 600 800 600 1100 800", e.spec.el("hill")["d"]!!.jsonPrimitive.content)
    }

    @Test fun relativePathsShiftOnlyTheirStart() {
        assertEquals("m 15 25 l 5 5", PathShift.shift("m10 20 l5 5", 5.0, 5.0))
        assertEquals("M 15 25 L 25 35 Z", PathShift.shift("M10,20L20,30Z", 5.0, 5.0))
    }

    @Test fun addDeleteAndBadEditsAreReported() {
        val add = DrawOps.apply(drawing, ops("""[{"op":"add","element":{"type":"rect","x":1,"y":2,"w":3,"h":4}}]"""))
        assertNull(add.error)
        assertEquals(setOf("e4"), add.changed)
        val del = DrawOps.apply(drawing, ops("""[{"op":"delete","id":"sun"}]"""))
        assertEquals(2, del.spec!!["elements"]!!.jsonArray.size)
        assertTrue(DrawOps.apply(drawing, ops("""[{"op":"delete","id":"moon"}]""")).error!!.contains("No element with id moon"))
        assertTrue(DrawOps.apply(drawing, ops("""[{"op":"explode","id":"sun"}]""")).error!!.contains("Unknown op"))
        assertTrue(DrawOps.apply(drawing, ops("""[{"op":"update","id":"sun","fill":"javascript:x"}]""")).error!!.contains("Bad color"))
        assertTrue(DrawOps.apply(drawing, ops("""[{"op":"update","id":"sun","onclick":"x"}]""")).error!!.contains("Unknown field"))
    }

    @Test fun deletingA3dParentRemovesWhatHangsOnIt() {
        val scene = obj("""{"objects":[{"id":"sun","shape":"sphere"},{"id":"earth","shape":"sphere","parent":"sun"},{"id":"moon","shape":"sphere","parent":"earth"},{"id":"star","shape":"box"}]}""")
        val e = SceneOps.apply(scene, ops("""[{"op":"delete","id":"sun"}]"""))
        assertNull(e.error)
        assertEquals(listOf("star"), e.spec!!["objects"]!!.jsonArray.map { it.jsonObject["id"]!!.jsonPrimitive.content })
        val moved = SceneOps.apply(scene, ops("""[{"op":"move","id":"star","dx":1,"dz":-2},{"op":"recolor","id":"earth","color":"#2255FF"}]"""))
        assertEquals("[1.0,0.0,-2.0]", moved.spec!!["objects"]!!.jsonArray[3].jsonObject["position"].toString())
        assertEquals(setOf("star", "earth"), moved.changed)
    }

    @Test fun documentSheetAndSlideEdits() {
        val doc = obj("""{"blocks":[{"type":"heading","text":"A"},{"type":"paragraph","text":"B"}]}""")
        val d = DocOps.apply("doc", doc, ops("""[{"op":"insert","at":1,"block":{"type":"paragraph","text":"new"}},{"op":"format","at":0,"level":2,"bold":true},{"op":"delete","at":2}]"""))
        assertNull(d.error)
        assertEquals("""{"blocks":[{"type":"heading","text":"A","level":2,"bold":true},{"type":"paragraph","text":"new"}]}""", d.spec.toString())
        assertTrue(DocOps.apply("doc", doc, ops("""[{"op":"replace","at":9,"block":{"type":"paragraph","text":"x"}}]""")).error!!.contains("No block"))

        val sheet = obj("""{"sheets":[{"name":"Budget","cells":{"A1":"x"}},{"name":"Other","cells":{}}]}""")
        val s = DocOps.apply("sheet", sheet, ops("""[{"op":"replace","at":"b2","value":"=A1"},{"op":"replace","at":"Other!C3","value":5},{"op":"format","at":"B2","number_format":"0.00"},{"op":"delete","at":"A1"}]"""))
        assertNull(s.error)
        assertEquals("""{"sheets":[{"name":"Budget","cells":{"B2":"=A1"},"number_formats":{"B2":"0.00"}},{"name":"Other","cells":{"C3":5}}]}""", s.spec.toString())
        assertTrue(DocOps.apply("sheet", sheet, ops("""[{"op":"replace","at":"B2","value":"1","sheet":"Nope"}]""")).error!!.contains("No sheet"))

        val slides = obj("""{"slides":[{"layout":"title","title":"Hi"}]}""")
        val sl = DocOps.apply("slides", slides, ops("""[{"op":"insert","slide":{"layout":"bullets","title":"Two","bullets":["a"]}},{"op":"format","at":0,"layout":"quote"}]"""))
        assertNull(sl.error)
        assertEquals(2, sl.spec!!["slides"]!!.jsonArray.size)
        assertEquals("quote", sl.spec["slides"]!!.jsonArray[0].jsonObject["layout"]!!.jsonPrimitive.content)
    }

    @Test fun idsAreAssignedOnce() {
        val a = StudioIds.assign(Json.parseToJsonElement("""[{"type":"circle","r":1},{"id":"e1","type":"circle","r":1},{"type":"circle","r":1}]""") as JsonArray, "e")
        assertEquals(listOf("e2", "e1", "e3"), a.map { it.jsonObject["id"]!!.jsonPrimitive.content })
    }
}
