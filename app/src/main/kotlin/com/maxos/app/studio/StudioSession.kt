package com.maxos.app.studio

import com.maxos.app.studio.StudioValidator.text
import com.maxos.app.studio.office.StudioPicture
import java.io.File
import java.security.SecureRandom
import java.util.Base64
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** One thing for the renderer to draw. [changed] limits the animation to edited ids; null animates everything. */
data class StudioRender(val kind: String, val spec: JsonObject, val animate: Boolean, val changed: Set<String>? = null) {
    fun options(reduced: Boolean): String = buildJsonObject {
        put("animate", animate)
        put("reduced", reduced)
        changed?.let { ids -> put("changed", JsonArray(ids.map(::JsonPrimitive))) }
    }.toString()
}

/** Pictures Studio made or the user picked, kept in app storage and named by id. */
interface StudioAssets {
    fun put(bytes: ByteArray, mime: String): String
    fun get(id: String): StudioPicture?
}

class FileAssets(private val dir: File, private val random: SecureRandom = SecureRandom()) : StudioAssets {
    override fun put(bytes: ByteArray, mime: String): String {
        dir.mkdirs()
        val id = "img-" + Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(9).also(random::nextBytes)).replace('_', 'x')
        File(dir, id).writeBytes(bytes)
        return id
    }

    override fun get(id: String): StudioPicture? {
        if (!StudioValidator.ID.matches(id)) return null
        val f = File(dir, id)
        return if (f.isFile) StudioPicture.of(f.readBytes()) else null
    }
}

/** Saved Studio work, reopened with doc_open. Titles are data: file names are hashed, never built from them. */
interface StudioLibrary {
    fun save(doc: StudioDoc)
    fun find(name: String): StudioDoc?
    fun titles(): List<String>
}

class JsonFileLibrary(private val dir: File) : StudioLibrary {
    override fun save(doc: StudioDoc) {
        dir.mkdirs()
        val body = buildJsonObject {
            put("kind", doc.kind)
            put("title", doc.title)
            put("spec", doc.spec)
        }
        File(dir, key(doc.title) + ".json").writeText(body.toString())
    }

    override fun find(name: String): StudioDoc? {
        val all = load()
        val wanted = name.trim().lowercase()
        return all.firstOrNull { it.title.lowercase() == wanted } ?: all.firstOrNull { it.title.lowercase().contains(wanted) }
    }

    override fun titles(): List<String> = load().map { it.title }

    private fun load(): List<StudioDoc> = dir.listFiles { f -> f.name.endsWith(".json") }.orEmpty().sortedByDescending { it.lastModified() }.mapNotNull { f ->
        runCatching {
            val o = Json.parseToJsonElement(f.readText()).jsonObject
            StudioDoc(text(o["kind"]) ?: return@runCatching null, text(o["title"]).orEmpty(), o["spec"] as JsonObject)
        }.getOrNull()
    }

    private fun key(title: String): String = java.security.MessageDigest.getInstance("SHA-256").digest(title.lowercase().toByteArray()).joinToString("") { "%02x".format(java.util.Locale.ROOT, it) }.take(24)
}

/**
 * What Studio is working on, with 50 steps of undo. The model's specs are checked here before the
 * renderer sees them; edits name ids, so only the changed parts animate again.
 */
class StudioSession(private val assets: StudioAssets) {
    private val history = StudioHistory<StudioDoc?>(null)

    @Volatile var listener: ((StudioRender) -> Unit)? = null

    /** The last thing drawn, so a screen that opens late can show it. */
    @Volatile var last: StudioRender? = null
        private set

    val current: StudioDoc? get() = history.value

    fun draw(args: JsonObject): String? {
        StudioValidator.drawing(args)?.let { return it }
        val spec = buildJsonObject {
            text(args["background"])?.let { put("background", it) }
            put("elements", StudioIds.assign(args["elements"] as JsonArray, "e"))
        }
        return commit(StudioDoc(StudioKinds.DRAWING, "Drawing", spec), animate = true)
    }

    fun scene(args: JsonObject): String? {
        StudioValidator.scene3d(args)?.let { return it }
        val spec = JsonObject(LinkedHashMap(args).apply { put("objects", StudioIds.assign(args["objects"] as JsonArray, "o")) })
        return commit(StudioDoc(StudioKinds.SCENE, "3D scene", spec), animate = true)
    }

    fun doc(kind: String, title: String, content: JsonObject): String? {
        if (kind !in StudioKinds.DOCS) return "Use doc, sheet or slides."
        if (title.isBlank()) return "Missing title."
        DocValidator.content(kind, content)?.let { return it }
        return commit(StudioDoc(kind, title.take(120), content), animate = true)
    }

    /** Shown while an image is being made; not part of the undo history. */
    fun imagining(prompt: String, aspect: String?) {
        emit(
            StudioRender(
                StudioKinds.IMAGE,
                buildJsonObject {
                    put("phase", "imagining")
                    put("prompt", prompt.take(200))
                    aspect?.let { put("aspect", it) }
                },
                animate = true
            )
        )
    }

    fun image(asset: String, title: String, aspect: String?, ai: Boolean): String? {
        assets.get(asset) ?: return "That picture is gone."
        val spec = buildJsonObject {
            put("asset", asset)
            put("ai", ai)
            aspect?.let { put("aspect", it) }
        }
        return commit(StudioDoc(StudioKinds.IMAGE, title.take(80), spec), animate = ai)
    }

    fun refused(message: String) {
        val spec = buildJsonObject {
            put("phase", "refused")
            put("message", message)
        }
        emit(StudioRender(StudioKinds.IMAGE, spec, animate = false))
    }

    /** The current or most recent picture, for edit_last. */
    fun lastImage(): Pair<String, StudioPicture>? {
        val doc = current?.takeIf { it.kind == StudioKinds.IMAGE } ?: return null
        val id = text(doc.spec["asset"]) ?: return null
        return assets.get(id)?.let { id to it }
    }

    fun edit(ops: JsonArray?): Edited {
        val doc = current ?: return Edited(error = "Nothing is open in Studio yet.")
        val result = when (doc.kind) {
            StudioKinds.DRAWING -> DrawOps.apply(doc.spec, ops)
            StudioKinds.SCENE -> SceneOps.apply(doc.spec, ops)
            StudioKinds.IMAGE -> Edited(error = "To change a picture, call studio_image with edit_last.")
            else -> DocOps.apply(doc.kind, doc.spec, ops)
        }
        val spec = result.spec ?: return result
        history.set(doc.copy(spec = spec))
        emit(render(history.value ?: return result, animate = true, changed = result.changed))
        return result
    }

    fun clear(): String? {
        val doc = current ?: return "Studio is already empty."
        val empty = when (doc.kind) {
            StudioKinds.DRAWING -> JsonObject(LinkedHashMap(doc.spec).apply { put("elements", JsonArray(emptyList())) })

            StudioKinds.SCENE -> JsonObject(LinkedHashMap(doc.spec).apply { put("objects", JsonArray(emptyList())) })

            StudioKinds.DOC -> buildJsonObject { put("blocks", JsonArray(emptyList())) }

            StudioKinds.SHEET -> buildJsonObject {
                val sheet = buildJsonObject {
                    put("name", "Sheet1")
                    putJsonObject("cells") {}
                }
                put("sheets", JsonArray(listOf(sheet)))
            }

            StudioKinds.SLIDES -> buildJsonObject { put("slides", JsonArray(emptyList())) }

            else -> buildJsonObject { put("elements", JsonArray(emptyList())) }
        }
        val kind = if (doc.kind == StudioKinds.IMAGE) StudioKinds.DRAWING else doc.kind
        return commit(StudioDoc(kind, doc.title, empty), animate = false)
    }

    fun undo(): Boolean = history.undo().also { if (it) replay() }

    fun redo(): Boolean = history.redo().also { if (it) replay() }

    fun load(doc: StudioDoc): String? {
        val error = when (doc.kind) {
            StudioKinds.DRAWING -> StudioValidator.drawing(doc.spec)
            StudioKinds.SCENE -> StudioValidator.scene3d(doc.spec)
            StudioKinds.IMAGE -> if (lastAsset(doc) == null) "That picture is gone." else null
            in StudioKinds.DOCS -> DocValidator.content(doc.kind, doc.spec)
            else -> "Unknown Studio file."
        }
        return error ?: commit(doc, animate = false)
    }

    /** Re-sends what is open, without animation (screen came back, undo, redo). */
    fun replay() {
        val doc = current
        if (doc == null) {
            emit(StudioRender(StudioKinds.DRAWING, buildJsonObject { put("elements", JsonArray(emptyList())) }, animate = false))
        } else {
            emit(render(doc, animate = false, changed = null))
        }
    }

    /** One-line state for the 'now' line: what is open and how big it is. */
    fun describe(): String? {
        val doc = current ?: return null
        val size = when (doc.kind) {
            StudioKinds.DRAWING -> "${(doc.spec["elements"] as? JsonArray)?.size ?: 0} shapes"
            StudioKinds.SCENE -> "${(doc.spec["objects"] as? JsonArray)?.size ?: 0} objects"
            StudioKinds.DOC -> "${(doc.spec["blocks"] as? JsonArray)?.size ?: 0} blocks"
            StudioKinds.SHEET -> "${(doc.spec["sheets"] as? JsonArray)?.size ?: 0} sheets"
            StudioKinds.SLIDES -> "${(doc.spec["slides"] as? JsonArray)?.size ?: 0} slides"
            else -> if (doc.spec["ai"] == JsonPrimitive(true)) "AI image" else "photo"
        }
        return "Studio: ${doc.kind} \"${doc.title}\" ($size)"
    }

    private fun lastAsset(doc: StudioDoc): StudioPicture? = text(doc.spec["asset"])?.let(assets::get)

    private fun commit(doc: StudioDoc, animate: Boolean): String? {
        history.set(doc)
        emit(render(doc, animate, changed = null))
        return null
    }

    private fun emit(r: StudioRender) {
        last = r
        listener?.invoke(r)
    }

    /** The renderer's view of [doc]: images become data URLs and sheets carry their computed values. */
    fun render(doc: StudioDoc, animate: Boolean, changed: Set<String>?): StudioRender {
        val spec = when (doc.kind) {
            StudioKinds.IMAGE -> {
                val pic = lastAsset(doc)
                buildJsonObject {
                    put("phase", if (pic != null) "ready" else "refused")
                    if (pic != null) put("src", dataUrl(pic)) else put("message", "That picture is gone.")
                    put("ai", doc.spec["ai"] ?: JsonPrimitive(false))
                    doc.spec["aspect"]?.let { put("aspect", it) }
                    put("animate", animate)
                }
            }

            StudioKinds.SHEET -> JsonObject(LinkedHashMap(SheetView.render(doc.spec)).apply { put("title", JsonPrimitive(doc.title)) })

            StudioKinds.DOC, StudioKinds.SLIDES -> {
                val key = if (doc.kind == StudioKinds.DOC) "blocks" else "slides"
                val refs = (doc.spec[key] as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject)?.let { o -> text(o["image_ref"]) } }.toSet()
                JsonObject(
                    LinkedHashMap(doc.spec).apply {
                        put("title", JsonPrimitive(doc.title))
                        put("images", buildJsonObject { refs.forEach { ref -> assets.get(ref)?.let { put(ref, dataUrl(it)) } } })
                    }
                )
            }

            else -> doc.spec
        }
        return StudioRender(doc.kind, spec, animate, changed?.takeIf { doc.kind in setOf(StudioKinds.DRAWING, StudioKinds.SCENE) })
    }

    private fun dataUrl(p: StudioPicture) = "data:${p.mime};base64," + Base64.getEncoder().encodeToString(p.bytes)
}
