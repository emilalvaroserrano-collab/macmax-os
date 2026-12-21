package com.maxos.app.studio

import com.maxos.app.studio.StudioValidator.number
import com.maxos.app.studio.StudioValidator.text
import java.util.Locale
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/** The outcome of an edit: the new spec and the ids that changed (so only they animate), or why it failed. */
data class Edited(val spec: JsonObject? = null, val changed: Set<String> = emptySet(), val error: String? = null)

private fun JsonObject.with(vararg pairs: Pair<String, JsonElement?>): JsonObject {
    val m = LinkedHashMap(this)
    for ((k, v) in pairs) if (v == null) m.remove(k) else m[k] = v
    return JsonObject(m)
}

private fun nums(v: List<Double>) = JsonArray(v.map { JsonPrimitive(round(it)) })

private fun round(v: Double): Double = Math.round(v * 1000.0) / 1000.0

/** Gives every element or object an id, so edits can name it. Existing ids are kept. */
object StudioIds {
    fun assign(items: JsonArray, prefix: String): JsonArray {
        val used = items.mapNotNull { (it as? JsonObject)?.let { o -> text(o["id"]) } }.toMutableSet()
        var n = 1
        return JsonArray(
            items.map { e ->
                val o = e as JsonObject
                if (text(o["id"]) != null) {
                    o
                } else {
                    while ("$prefix$n" in used) n++
                    val id = "$prefix$n"
                    used += id
                    o.with("id" to JsonPrimitive(id))
                }
            }
        )
    }

    fun next(items: List<JsonObject>, prefix: String): String {
        val used = items.mapNotNull { text(it["id"]) }.toSet()
        var n = items.size + 1
        while ("$prefix$n" in used) n++
        return "$prefix$n"
    }
}

/** Moves SVG path data. Absolute M/L/C/Q pairs shift; relative ones only in the opening move. */
object PathShift {
    private val TOKEN = Regex("[MLCQZmlcqz]|-?(?:\\d+\\.?\\d*|\\.\\d+)(?:[eE][-+]?\\d+)?")

    fun shift(d: String, dx: Double, dy: Double): String {
        val tokens = TOKEN.findAll(d).map { it.value }.toList()
        val out = StringBuilder()
        var command = 'M'
        var index = 0
        var first = true
        for (t in tokens) {
            if (t.length == 1 && t[0].isLetter()) {
                if (out.isNotEmpty()) out.append(' ')
                out.append(t)
                command = t[0]
                index = 0
                continue
            }
            val v = t.toDouble()
            val absolute = command.isUpperCase() || (first && command == 'm' && index < 2)
            val moved = when {
                !absolute -> v
                index % 2 == 0 -> v + dx
                else -> v + dy
            }
            out.append(' ').append(format(moved))
            index++
            if (command.lowercaseChar() == 'm' && index >= 2) first = false
        }
        return out.toString().trim()
    }

    /** The first point of a path, for absolute moves. */
    fun start(d: String): Pair<Double, Double>? {
        val n = TOKEN.findAll(d).map { it.value }.filter { !it[0].isLetter() }.take(2).map { it.toDouble() }.toList()
        return if (n.size == 2) n[0] to n[1] else null
    }

    private fun format(v: Double): String {
        val r = round(v)
        return if (r == Math.floor(r) && kotlin.math.abs(r) < 1e15) r.toLong().toString() else String.format(Locale.ROOT, "%s", r)
    }
}

/** `studio_edit` on a drawing: add, update, delete, move, recolor, by element id. */
object DrawOps {
    val OPS = setOf("add", "update", "delete", "move", "recolor")

    fun apply(spec: JsonObject, ops: JsonArray?): Edited {
        StudioValidator.ops(ops, OPS)?.let { return Edited(error = it) }
        val elements = (spec["elements"] as? JsonArray).orEmpty().map { it as JsonObject }.toMutableList()
        val changed = LinkedHashSet<String>()
        for (raw in ops.orEmpty()) {
            val op = raw as JsonObject
            val name = text(op["op"]).orEmpty()
            if (name == "add") {
                val e = op["element"] as? JsonObject ?: return Edited(error = "add needs an element.")
                val id = text(e["id"]) ?: StudioIds.next(elements, "e")
                if (elements.any { text(it["id"]) == id }) return Edited(error = "Two elements use the id $id.")
                elements += e.with("id" to JsonPrimitive(id))
                changed += id
                continue
            }
            val id = text(op["id"]) ?: return Edited(error = "$name needs an id.")
            val at = elements.indexOfFirst { text(it["id"]) == id }
            if (at < 0) return Edited(error = "No element with id $id. Use the ids from studio_draw.")
            val e = elements[at]
            when (name) {
                "delete" -> {
                    elements.removeAt(at)
                    changed -= id
                }

                "update" -> {
                    val fields = op - setOf("op", "id")
                    elements[at] = JsonObject(LinkedHashMap(e).apply { putAll(fields) })
                    changed += id
                }

                "recolor" -> {
                    elements[at] = e.with("stroke" to (op["stroke"] ?: e["stroke"]), "fill" to (op["fill"] ?: e["fill"]))
                    changed += id
                }

                "move" -> {
                    elements[at] = move(e, op) ?: return Edited(error = "move needs dx/dy or x/y.")
                    changed += id
                }
            }
        }
        val next = spec.with("elements" to JsonArray(elements))
        StudioValidator.drawing(next)?.let { return Edited(error = it) }
        return Edited(next, changed)
    }

    private fun move(e: JsonObject, op: JsonObject): JsonObject? {
        val (dx, dy) = delta(e, op) ?: return null
        var out = e
        number(e["x"])?.let { out = out.with("x" to JsonPrimitive(round(it + dx))) }
        number(e["y"])?.let { out = out.with("y" to JsonPrimitive(round(it + dy))) }
        (e["points"] as? JsonArray)?.let { pts ->
            val moved = pts.mapIndexed { i, v -> (number(v) ?: 0.0) + if (i % 2 == 0) dx else dy }
            out = out.with("points" to nums(moved))
        }
        text(e["d"])?.let { out = out.with("d" to JsonPrimitive(PathShift.shift(it, dx, dy))) }
        return out
    }

    private fun delta(e: JsonObject, op: JsonObject): Pair<Double, Double>? {
        val dx = number(op["dx"])
        val dy = number(op["dy"])
        if (dx != null || dy != null) return (dx ?: 0.0) to (dy ?: 0.0)
        val x = number(op["x"])
        val y = number(op["y"])
        if (x == null && y == null) return null
        val origin = when {
            number(e["x"]) != null || number(e["y"]) != null -> (number(e["x"]) ?: 0.0) to (number(e["y"]) ?: 0.0)
            e["points"] is JsonArray -> (e["points"] as JsonArray).let { (number(it.getOrNull(0)) ?: 0.0) to (number(it.getOrNull(1)) ?: 0.0) }
            else -> text(e["d"])?.let(PathShift::start) ?: (0.0 to 0.0)
        }
        return ((x ?: origin.first) - origin.first) to ((y ?: origin.second) - origin.second)
    }
}

/** `studio_edit` on a 3D scene. Deleting an object also removes the objects attached to it. */
object SceneOps {
    val OPS = setOf("add", "update", "delete", "move", "recolor")

    fun apply(spec: JsonObject, ops: JsonArray?): Edited {
        StudioValidator.ops(ops, OPS)?.let { return Edited(error = it) }
        val objects = (spec["objects"] as? JsonArray).orEmpty().map { it as JsonObject }.toMutableList()
        val changed = LinkedHashSet<String>()
        for (raw in ops.orEmpty()) {
            val op = raw as JsonObject
            val name = text(op["op"]).orEmpty()
            if (name == "add") {
                val o = op["object"] as? JsonObject ?: return Edited(error = "add needs an object.")
                val id = text(o["id"]) ?: StudioIds.next(objects, "o")
                if (objects.any { text(it["id"]) == id }) return Edited(error = "Two objects use the id $id.")
                objects += o.with("id" to JsonPrimitive(id))
                changed += id
                continue
            }
            val id = text(op["id"]) ?: return Edited(error = "$name needs an id.")
            val at = objects.indexOfFirst { text(it["id"]) == id }
            if (at < 0) return Edited(error = "No object with id $id. Use the ids from studio_scene3d.")
            val o = objects[at]
            when (name) {
                "delete" -> {
                    val gone = descendants(objects, id) + id
                    objects.removeAll { text(it["id"]) in gone }
                    changed -= gone
                }

                "update" -> {
                    objects[at] = JsonObject(LinkedHashMap(o).apply { putAll(op - setOf("op", "id")) })
                    changed += id
                }

                "recolor" -> {
                    objects[at] = o.with("color" to (op["color"] ?: o["color"]), "emissive" to (op["emissive"] ?: o["emissive"]))
                    changed += id
                }

                "move" -> {
                    val p = (o["position"] as? JsonArray)?.map { number(it) ?: 0.0 } ?: listOf(0.0, 0.0, 0.0)
                    val target = (op["position"] as? JsonArray)?.map { number(it) ?: 0.0 }
                    val next = when {
                        target != null && target.size == 3 -> target
                        listOf("dx", "dy", "dz").any { op[it] != null } -> listOf(p[0] + (number(op["dx"]) ?: 0.0), p[1] + (number(op["dy"]) ?: 0.0), p[2] + (number(op["dz"]) ?: 0.0))
                        else -> return Edited(error = "move needs position or dx/dy/dz.")
                    }
                    objects[at] = o.with("position" to nums(next))
                    changed += id
                }
            }
        }
        val next = spec.with("objects" to JsonArray(objects))
        StudioValidator.scene3d(next)?.let { return Edited(error = it) }
        return Edited(next, changed)
    }

    private fun descendants(objects: List<JsonObject>, id: String): Set<String> {
        val out = LinkedHashSet<String>()
        var frontier = setOf(id)
        while (frontier.isNotEmpty()) {
            frontier = objects.filter { text(it["parent"]) in frontier }.mapNotNull { text(it["id"]) }.filter { out.add(it) }.toSet()
        }
        return out
    }
}

/** `doc_edit`: insert, replace, delete and format blocks, cells or slides. */
object DocOps {
    val OPS = setOf("insert", "replace", "delete", "format")
    private val FORMAT_FIELDS = setOf("level", "bold", "italic", "align")

    fun apply(kind: String, content: JsonObject, ops: JsonArray?): Edited {
        StudioValidator.ops(ops, OPS)?.let { return Edited(error = it) }
        val result = when (kind) {
            StudioKinds.DOC -> list(content, "blocks", "block", ops ?: JsonArray(emptyList()), "b")
            StudioKinds.SLIDES -> list(content, "slides", "slide", ops ?: JsonArray(emptyList()), "s")
            StudioKinds.SHEET -> cells(content, ops ?: JsonArray(emptyList()))
            else -> Edited(error = "doc_edit works on documents, sheets and slides.")
        }
        val next = result.spec ?: return result
        DocValidator.content(kind, next)?.let { return Edited(error = it) }
        return result
    }

    private fun list(content: JsonObject, key: String, item: String, ops: JsonArray, tag: String): Edited {
        val items = (content[key] as? JsonArray).orEmpty().map { it as? JsonObject ?: return Edited(error = "Bad $item.") }.toMutableList()
        val changed = LinkedHashSet<String>()
        for (raw in ops) {
            val op = raw as JsonObject
            val name = text(op["op"]).orEmpty()
            val at = (op["at"] as? JsonPrimitive)?.intOrNull
            when (name) {
                "insert" -> {
                    val value = op[item] as? JsonObject ?: return Edited(error = "insert needs $item.")
                    val index = (at ?: items.size).coerceIn(0, items.size)
                    items.add(index, value)
                    changed += "$tag$index"
                }

                "replace" -> {
                    val value = op[item] as? JsonObject ?: return Edited(error = "replace needs $item.")
                    val index = at?.takeIf { it in items.indices } ?: return Edited(error = "No $item at ${op["at"]}.")
                    items[index] = value
                    changed += "$tag$index"
                }

                "delete" -> {
                    val index = at?.takeIf { it in items.indices } ?: return Edited(error = "No $item at ${op["at"]}.")
                    items.removeAt(index)
                }

                "format" -> {
                    val index = at?.takeIf { it in items.indices } ?: return Edited(error = "No $item at ${op["at"]}.")
                    val fields = if (item == "slide") op.filterKeys { it == "layout" } else op.filterKeys { it in FORMAT_FIELDS }
                    if (fields.isEmpty()) return Edited(error = "format needs ${if (item == "slide") "layout" else "level, bold, italic or align"}.")
                    items[index] = JsonObject(LinkedHashMap(items[index]).apply { putAll(fields) })
                    changed += "$tag$index"
                }
            }
        }
        return Edited(content.with(key to JsonArray(items)), changed)
    }

    private fun cells(content: JsonObject, ops: JsonArray): Edited {
        val sheets = (content["sheets"] as? JsonArray).orEmpty().map { it as? JsonObject ?: return Edited(error = "Bad sheet.") }.toMutableList()
        if (sheets.isEmpty()) sheets += JsonObject(mapOf("name" to JsonPrimitive("Sheet1"), "cells" to JsonObject(emptyMap())))
        val changed = LinkedHashSet<String>()
        for (raw in ops) {
            val op = raw as JsonObject
            val name = text(op["op"]).orEmpty()
            val at = text(op["at"]) ?: return Edited(error = "$name needs at, like \"B2\" or \"Sheet2!B2\".")
            val sheetName = text(op["sheet"]) ?: at.substringBefore('!', "").ifEmpty { null }
            val ref = at.substringAfter('!').uppercase(Locale.ROOT)
            CellRef.parse(ref) ?: return Edited(error = "Bad cell $at.")
            val si = if (sheetName == null) 0 else sheets.indexOfFirst { text(it["name"]).equals(sheetName, true) }
            if (si < 0) return Edited(error = "No sheet named $sheetName.")
            val sheet = sheets[si]
            val cells = LinkedHashMap((sheet["cells"] as? JsonObject).orEmpty())
            val formats = LinkedHashMap((sheet["number_formats"] as? JsonObject).orEmpty())
            when (name) {
                "insert", "replace" -> {
                    val value = op["value"] as? JsonPrimitive ?: return Edited(error = "$name needs value.")
                    cells[ref] = value
                }

                "delete" -> cells.remove(ref)

                "format" -> {
                    val format = text(op["number_format"]) ?: return Edited(error = "format needs number_format.")
                    formats[ref] = JsonPrimitive(format)
                }
            }
            sheets[si] = sheet.with("cells" to JsonObject(cells), "number_formats" to formats.takeIf { it.isNotEmpty() }?.let(::JsonObject))
            changed += if (si == 0) ref else "${text(sheet["name"])}!$ref"
        }
        return Edited(content.with("sheets" to JsonArray(sheets)), changed)
    }
}
