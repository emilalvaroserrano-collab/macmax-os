package com.maxos.app.studio

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull

/** What Studio is showing. Docs, sheets and slides share the document tools. */
object StudioKinds {
    const val DRAWING = "drawing"
    const val SCENE = "3d"
    const val IMAGE = "image"
    const val DOC = "doc"
    const val SHEET = "sheet"
    const val SLIDES = "slides"
    val DOCS = setOf(DOC, SHEET, SLIDES)
}

/** One Studio piece of work: the JSON spec the renderer draws and the writers export. */
data class StudioDoc(val kind: String, val title: String, val spec: JsonObject)

/**
 * JSON-only Studio specs. The model never sends JavaScript or HTML: every field is known, every
 * number is in range, colours are hex, paths use M/L/C/Q/Z only. Anything else is refused.
 */
object StudioValidator {
    val COLOR = Regex("^#(?:[0-9a-fA-F]{3}|[0-9a-fA-F]{6})$")
    val ID = Regex("^[A-Za-z0-9_-]{1,40}$")
    private val PATH = Regex("^[MLCQZmlcqz0-9.,\\s-]+$")
    private val TYPES = setOf("line", "polyline", "path", "circle", "ellipse", "rect", "polygon", "text")
    private val SCHEMA = setOf("id", "type", "points", "d", "x", "y", "w", "h", "r", "text", "size", "stroke", "strokeWidth", "fill", "layer")
    val SHAPES = setOf("box", "sphere", "cylinder", "cone", "torus", "plane", "capsule", "text")
    private val OBJECT_SCHEMA = setOf("id", "shape", "size", "position", "rotation", "color", "metalness", "roughness", "emissive", "text", "parent", "animate")
    private val ANIMATIONS = setOf("none", "spin", "bob", "pulse", "orbit")
    private val LIGHTS = setOf("ambient", "directional", "point", "spot")
    private const val COORD_MIN = -200.0
    private const val COORD_MAX = 1200.0

    /** Checks a whole `studio_draw` request: background plus elements. */
    fun drawing(args: JsonObject): String? {
        args["background"]?.let { if (!isColor(it)) return "Bad background color." }
        val elements = args["elements"] as? JsonArray ?: return "Missing elements."
        return draw(elements)
    }

    fun draw(elements: JsonArray): String? {
        if (elements.size > 400) return "At most 400 elements."
        val ids = HashSet<String>()
        elements.forEachIndexed { i, e ->
            val o = e as? JsonObject ?: return "Element $i must be an object."
            element(o, i)?.let { return it }
            text(o["id"])?.let { if (!ids.add(it)) return "Two elements use the id $it." }
        }
        return null
    }

    fun element(o: JsonObject, i: Int): String? {
        val unknown = o.keys - SCHEMA
        if (unknown.isNotEmpty()) return "Unknown field ${unknown.first()} on element $i."
        val type = text(o["type"]) ?: return "Element $i has no type."
        if (type !in TYPES) return "Unknown element type $type."
        o["id"]?.let { if (text(it)?.let(ID::matches) != true) return "Bad id on element $i." }
        o["d"]?.let { d ->
            val path = text(d) ?: return "Unsafe path on element $i."
            if (path.length > 20_000 || !PATH.matches(path) || !path.trimStart().startsWith("M", ignoreCase = true)) return "Unsafe path on element $i."
        }
        for (k in listOf("stroke", "fill")) {
            o[k]?.let { c -> if (!isColor(c) && text(c) != "none") return "Bad color on element $i." }
        }
        for ((k, range) in listOf("x" to COORD_MIN..COORD_MAX, "y" to COORD_MIN..COORD_MAX, "w" to 0.0..1400.0, "h" to 0.0..1400.0, "r" to 0.0..1000.0, "size" to 4.0..400.0, "strokeWidth" to 0.5..60.0, "layer" to -100.0..100.0)) {
            o[k]?.let { v -> if (number(v)?.let { it in range } != true) return "Bad $k on element $i." }
        }
        o["points"]?.let { p ->
            val pts = p as? JsonArray ?: return "Bad points on element $i."
            if (pts.size > 2000 || pts.size % 2 != 0 || pts.any { v -> number(v)?.let { it in COORD_MIN..COORD_MAX } != true }) return "Bad points on element $i."
        }
        val pointCount = (o["points"] as? JsonArray)?.size ?: 0
        when (type) {
            "line" -> if (pointCount != 4) return "A line needs points [x1,y1,x2,y2] on element $i."
            "polyline" -> if (pointCount < 4) return "A polyline needs at least 2 points on element $i."
            "polygon" -> if (pointCount < 6) return "A polygon needs at least 3 points on element $i."
            "path" -> if (o["d"] == null) return "A path needs d on element $i."
            "circle" -> if (o["r"] == null) return "A circle needs r on element $i."
            "rect", "ellipse" -> if (o["w"] == null || o["h"] == null) return "A $type needs w and h on element $i."
            "text" -> if (text(o["text"]).isNullOrEmpty()) return "A text element needs text on element $i."
        }
        o["text"]?.let { if ((text(it)?.length ?: 0) > 500) return "Text too long on element $i." }
        return null
    }

    /** Checks a whole `studio_scene3d` request: background, camera, lights and objects. */
    fun scene3d(args: JsonObject): String? {
        args["background"]?.let { if (!isColor(it)) return "Bad background color." }
        args["camera"]?.let { cam ->
            val c = cam as? JsonObject ?: return "Bad camera."
            val unknown = c.keys - setOf("position", "lookAt", "fov")
            if (unknown.isNotEmpty()) return "Unknown camera field ${unknown.first()}."
            c["position"]?.let { if (!vec3(it, -1000.0..1000.0)) return "Bad camera position." }
            c["lookAt"]?.let { if (!vec3(it, -1000.0..1000.0)) return "Bad camera lookAt." }
            c["fov"]?.let { v -> if (number(v)?.let { it in 10.0..120.0 } != true) return "Camera fov must be 10 to 120." }
        }
        args["lights"]?.let { ls ->
            val lights = ls as? JsonArray ?: return "Bad lights."
            if (lights.size > 8) return "At most 8 lights."
            lights.forEachIndexed { i, l ->
                val o = l as? JsonObject ?: return "Light $i must be an object."
                val unknown = o.keys - setOf("type", "color", "intensity", "position")
                if (unknown.isNotEmpty()) return "Unknown field ${unknown.first()} on light $i."
                if (text(o["type"]) !in LIGHTS) return "Unknown light type on light $i."
                o["color"]?.let { if (!isColor(it)) return "Bad color on light $i." }
                o["intensity"]?.let { v -> if (number(v)?.let { it in 0.0..20.0 } != true) return "Bad intensity on light $i." }
                o["position"]?.let { if (!vec3(it, -1000.0..1000.0)) return "Bad position on light $i." }
            }
        }
        val objects = args["objects"] as? JsonArray ?: return "Missing objects."
        return scene(objects)
    }

    fun scene(objects: JsonArray): String? {
        if (objects.size > 200) return "At most 200 objects."
        val ids = HashSet<String>()
        objects.forEachIndexed { i, e ->
            val o = e as? JsonObject ?: return "Object $i must be an object."
            object3d(o, i)?.let { return it }
            text(o["id"])?.let { if (!ids.add(it)) return "Two objects use the id $it." }
        }
        val parents = objects.mapNotNull { e -> (e as JsonObject).let { o -> text(o["id"])?.let { it to text(o["parent"]) } } }.toMap()
        objects.forEachIndexed { i, e ->
            val parent = text((e as JsonObject)["parent"]) ?: return@forEachIndexed
            if (parent !in ids) return "Object $i has an unknown parent $parent."
            val seen = HashSet<String>()
            var at: String? = text(e["id"])
            while (at != null) {
                if (!seen.add(at)) return "Object $i is its own parent."
                at = parents[at]
            }
        }
        return null
    }

    fun object3d(o: JsonObject, i: Int): String? {
        val unknown = o.keys - OBJECT_SCHEMA
        if (unknown.isNotEmpty()) return "Unknown field ${unknown.first()} on object $i."
        val shape = text(o["shape"]).orEmpty()
        if (shape !in SHAPES) return "Unknown shape on object $i."
        o["id"]?.let { if (text(it)?.let(ID::matches) != true) return "Bad id on object $i." }
        o["parent"]?.let { if (text(it)?.let(ID::matches) != true) return "Bad parent on object $i." }
        o["size"]?.let { s ->
            val a = s as? JsonArray ?: return "Bad size on object $i."
            if (a.isEmpty() || a.size > 3 || a.any { v -> number(v)?.let { it in 0.01..100.0 } != true }) return "Sizes must be 0.01 to 100 on object $i."
        }
        o["position"]?.let { if (!vec3(it, -500.0..500.0)) return "Positions must be -500 to 500 on object $i." }
        o["rotation"]?.let { if (!vec3(it, -3600.0..3600.0)) return "Bad rotation on object $i." }
        for (k in listOf("color", "emissive")) o[k]?.let { if (!isColor(it)) return "Bad color on object $i." }
        for (k in listOf("metalness", "roughness")) o[k]?.let { v -> if (number(v)?.let { it in 0.0..1.0 } != true) return "Bad $k on object $i." }
        o["animate"]?.let { if (text(it) !in ANIMATIONS) return "Unknown animation on object $i." }
        if (shape == "text" && text(o["text"]).isNullOrEmpty()) return "A text object needs text on object $i."
        o["text"]?.let { if ((text(it)?.length ?: 0) > 200) return "Text too long on object $i." }
        return null
    }

    /** Edit lists: at most 100 known operations. */
    fun ops(ops: JsonArray?, allowed: Set<String>): String? {
        if (ops == null || ops.isEmpty()) return "Missing ops."
        if (ops.size > 100) return "At most 100 ops."
        ops.forEachIndexed { i, e ->
            val o = e as? JsonObject ?: return "Op $i must be an object."
            val name = text(o["op"]) ?: return "Op $i has no op."
            if (name !in allowed) return "Unknown op $name. Use ${allowed.joinToString("|")}."
        }
        return null
    }

    fun isColor(e: JsonElement?): Boolean = text(e)?.let(COLOR::matches) == true

    private fun vec3(e: JsonElement, range: ClosedFloatingPointRange<Double>): Boolean {
        val a = e as? JsonArray ?: return false
        return a.size == 3 && a.all { v -> number(v)?.let { it in range } == true }
    }

    /** A JSON number (not a string that looks like one). */
    fun number(e: JsonElement?): Double? {
        val p = e as? JsonPrimitive ?: return null
        if (p.isString || p is JsonNull) return null
        return p.doubleOrNull?.takeIf { it.isFinite() }
    }

    fun text(e: JsonElement?): String? {
        val p = e as? JsonPrimitive ?: return null
        if (p is JsonNull) return null
        return if (p.isString) p.content else p.contentOrNull?.takeIf { p.booleanOrNull == null && p.doubleOrNull == null }
    }
}

/** 50-step undo/redo for Studio documents. */
class StudioHistory<T>(initial: T) {
    private var current = initial
    private val past = ArrayDeque<T>()
    private val future = ArrayDeque<T>()

    val value get() = current
    fun set(next: T) {
        past.addLast(current)
        if (past.size > 50) past.removeFirst()
        current = next
        future.clear()
    }
    fun undo(): Boolean {
        if (past.isEmpty()) return false
        future.addFirst(current)
        current = past.removeLast()
        return true
    }
    fun redo(): Boolean {
        if (future.isEmpty()) return false
        past.addLast(current)
        current = future.removeFirst()
        return true
    }
}
