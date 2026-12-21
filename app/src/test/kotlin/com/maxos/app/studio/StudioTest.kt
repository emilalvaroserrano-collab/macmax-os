package com.maxos.app.studio

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StudioTest {
    private fun arr(s: String) = Json.parseToJsonElement(s) as JsonArray
    private fun obj(s: String) = Json.parseToJsonElement(s) as JsonObject

    @Test fun rejectsUnknownFieldsScriptsAndOversizedSpecs() {
        assertNull(StudioValidator.draw(arr("""[{"type":"rect","x":1,"w":10,"h":10}]""")))
        assertEquals("Unknown field onclick on element 0.", StudioValidator.draw(arr("""[{"type":"rect","onclick":"alert(1)"}]""")))
        assertEquals("Unsafe path on element 0.", StudioValidator.draw(arr("""[{"type":"path","d":"M0 0 L1 1 <script>"}]""")))
        assertEquals("Unsafe path on element 0.", StudioValidator.draw(arr("""[{"type":"path","d":"A 1 1 0 0 1 5 5"}]""")))
        assertEquals("Bad color on element 0.", StudioValidator.draw(arr("""[{"type":"rect","w":1,"h":1,"fill":"red;drop"}]""")))
        assertEquals("Bad color on element 0.", StudioValidator.draw(arr("""[{"type":"rect","w":1,"h":1,"stroke":"url(javascript:alert(1))"}]""")))
        assertEquals("Bad id on element 0.", StudioValidator.draw(arr("""[{"type":"rect","w":1,"h":1,"id":"\"><svg onload=x>"}]""")))
        val tooMany = (1..401).joinToString(",") { """{"type":"rect","x":$it,"w":1,"h":1}""" }
        assertTrue(StudioValidator.draw(arr("[$tooMany]"))!!.contains("400"))
        assertNull(StudioValidator.scene(arr("""[{"shape":"box"}]""")))
        assertTrue(StudioValidator.scene(arr("""[{"shape":"dragon"}]"""))!!.contains("Unknown shape"))
    }

    @Test fun drawingNumbersAndShapesAreChecked() {
        assertTrue(StudioValidator.draw(arr("""[{"type":"circle","x":5000,"y":1,"r":3}]"""))!!.contains("Bad x"))
        assertTrue(StudioValidator.draw(arr("""[{"type":"rect","w":1,"h":1,"strokeWidth":100}]"""))!!.contains("Bad strokeWidth"))
        assertTrue(StudioValidator.draw(arr("""[{"type":"rect","x":"10","w":1,"h":1}]"""))!!.contains("Bad x"))
        assertTrue(StudioValidator.draw(arr("""[{"type":"line","points":[0,0,10]}]"""))!!.contains("Bad points"))
        assertTrue(StudioValidator.draw(arr("""[{"type":"line","points":[0,0,10,10,20,20]}]"""))!!.contains("A line needs"))
        assertTrue(StudioValidator.draw(arr("""[{"type":"polygon","points":[0,0,10,10]}]"""))!!.contains("3 points"))
        assertTrue(StudioValidator.draw(arr("""[{"type":"circle","x":1,"y":1}]"""))!!.contains("needs r"))
        assertTrue(StudioValidator.draw(arr("""[{"type":"text","x":1,"y":1}]"""))!!.contains("needs text"))
        assertTrue(StudioValidator.draw(arr("""[{"id":"a","type":"circle","r":1},{"id":"a","type":"circle","r":2}]"""))!!.contains("Two elements"))
        assertNull(StudioValidator.drawing(obj("""{"background":"#fff","elements":[{"type":"path","d":"M 10 10 C 20 20, 40 20, 50 10 Z","fill":"none"}]}""")))
        assertEquals("Bad background color.", StudioValidator.drawing(obj("""{"background":"white","elements":[]}""")))
    }

    @Test fun scenesAreChecked() {
        assertNull(StudioValidator.scene3d(obj("""{"camera":{"position":[0,5,10],"fov":60},"lights":[{"type":"point","position":[1,2,3]}],"objects":[{"id":"sun","shape":"sphere","size":[2]},{"id":"earth","shape":"sphere","parent":"sun","animate":"orbit"}]}""")))
        assertTrue(StudioValidator.scene3d(obj("""{"objects":[{"shape":"box","size":[0]}]}"""))!!.contains("0.01 to 100"))
        assertTrue(StudioValidator.scene3d(obj("""{"objects":[{"shape":"box","position":[0,0,900]}]}"""))!!.contains("-500 to 500"))
        assertTrue(StudioValidator.scene3d(obj("""{"objects":[{"id":"a","shape":"box","parent":"b"}]}"""))!!.contains("unknown parent"))
        assertTrue(StudioValidator.scene3d(obj("""{"objects":[{"id":"a","shape":"box","parent":"b"},{"id":"b","shape":"box","parent":"a"}]}"""))!!.contains("own parent"))
        assertTrue(StudioValidator.scene3d(obj("""{"camera":{"fov":500},"objects":[]}"""))!!.contains("fov"))
        assertTrue(StudioValidator.scene3d(obj("""{"camera":{"script":1},"objects":[]}"""))!!.contains("Unknown camera field"))
        assertTrue(StudioValidator.scene3d(obj("""{"lights":[{"type":"laser"}],"objects":[]}"""))!!.contains("Unknown light"))
        assertTrue(StudioValidator.scene3d(obj("""{"objects":[{"shape":"text"}]}"""))!!.contains("needs text"))
        assertTrue(StudioValidator.scene3d(obj("""{"objects":[{"shape":"box","animate":"explode"}]}"""))!!.contains("Unknown animation"))
    }

    @Test fun documentsAreChecked() {
        assertNull(DocValidator.content("doc", obj("""{"blocks":[{"type":"heading","level":2,"text":"Hi"},{"type":"table","rows":[["a",1]]}]}""")))
        assertTrue(DocValidator.content("doc", obj("""{"blocks":[{"type":"html","text":"<b>"}]}"""))!!.contains("Unknown block type"))
        assertTrue(DocValidator.content("doc", obj("""{"blocks":[{"type":"paragraph","text":"x","style":"color:red"}]}"""))!!.contains("Unknown field style"))
        assertTrue(DocValidator.content("doc", obj("""{"blocks":[{"type":"heading","level":7,"text":"x"}]}"""))!!.contains("level"))
        assertTrue(DocValidator.content("sheet", obj("""{"sheets":[{"name":"S","cells":{"ZZZ1":"x"}}]}"""))!!.contains("Bad cell"))
        assertTrue(DocValidator.content("sheet", obj("""{"sheets":[{"name":"S","cells":{"A1":{"f":"x"}}}]}"""))!!.contains("text or a number"))
        assertTrue(DocValidator.content("sheet", obj("""{"sheets":[{"name":"S","cells":{},"number_formats":{"A":"[Red]0"}}]}"""))!!.contains("Use one of"))
        assertTrue(DocValidator.content("sheet", obj("""{"sheets":[{"name":"S","cells":{}},{"name":"s","cells":{}}]}"""))!!.contains("Two sheets"))
        assertTrue(DocValidator.content("slides", obj("""{"slides":[{"layout":"video"}]}"""))!!.contains("Unknown layout"))
        assertNull(DocValidator.content("slides", obj("""{"slides":[{"layout":"two_column","title":"T","left":["a"],"right":"b"}]}""")))
    }

    @Test fun undoRedoKeepFiftySteps() {
        val h = StudioHistory(0)
        repeat(60) { h.set(it) }
        repeat(50) { assertTrue(h.undo()) }
        assertFalse(h.undo())
        assertEquals(9, h.value)
        assertTrue(h.redo())
        assertEquals(10, h.value)
    }
}
