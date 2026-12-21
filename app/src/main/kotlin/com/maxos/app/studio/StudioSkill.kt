package com.maxos.app.studio

import com.maxos.app.agent.ToolResult
import com.maxos.app.agent.toStringMap
import com.maxos.app.core.ActivityBridge
import com.maxos.app.skills.Skill
import com.maxos.app.skills.Step
import com.maxos.app.skills.failed
import com.maxos.app.studio.office.ImageInfo
import java.io.File
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** What Studio needs from the phone: its screen, pictures of the canvas, and the save and share steps. */
interface StudioPlatform {
    /** Brings the Studio screen up (the session keeps going). */
    fun open()

    /** The canvas as PNG or JPEG, at most [size] pixels on the long side; null when Studio can't show it. */
    suspend fun snapshot(size: Int, jpeg: Boolean): ByteArray?

    suspend fun exportGlb(): ByteArray?

    /** Saves a file where the user keeps such files and says where; null when it couldn't. */
    suspend fun save(file: StudioFile): String?

    /** Opens the share sheet; the user picks the app or person. */
    suspend fun share(file: StudioFile): Boolean
}

/** The user's spending cap, read and fed by paid Studio work (images). */
interface StudioBudget {
    fun allowed(): Boolean
    fun spend(php: Float)
}

/** Uploads a file to the user's Drive and returns its link. */
fun interface StudioDrive {
    suspend fun upload(file: StudioFile, googleType: String?): String?
}

/** The view the Studio screen registers while it is open. */
interface StudioView {
    fun show(render: StudioRender)
    suspend fun snapshot(size: Int, jpeg: Boolean): ByteArray?
    suspend fun exportGlb(): ByteArray?
}

/** One Studio per app process: the session survives the screen closing and opening again. */
object StudioHost {
    @Volatile private var started: Triple<StudioSession, StudioAssets, StudioLibrary>? = null

    @Volatile var view: StudioView? = null
        private set

    /** Something was drawn while no screen was open: show it, animated, when the screen comes up. */
    @Volatile private var unseen = false

    /** Called by whoever needs Studio first (service or screen) with the app's private folder. */
    @Synchronized
    fun start(dir: File): Triple<StudioSession, StudioAssets, StudioLibrary> {
        started?.let { return it }
        val assets = FileAssets(File(dir, "studio/assets"))
        val session = StudioSession(assets)
        session.listener = { r ->
            val v = view
            if (v == null) unseen = true else v.show(r)
        }
        return Triple(session, assets, JsonFileLibrary(File(dir, "studio/library"))).also { started = it }
    }

    fun attach(v: StudioView) {
        view = v
        val s = started?.first ?: return
        val last = s.last
        if (unseen && last != null) v.show(last) else s.replay()
        unseen = false
    }

    fun detach(v: StudioView) {
        if (view === v) view = null
    }

    /** Waits briefly for the screen to come up after [StudioPlatform.open]. */
    suspend fun awaitView(ms: Long = 4_000): StudioView? = view ?: withTimeoutOrNull(ms) {
        while (view == null) kotlinx.coroutines.delay(100)
        view
    }
}

/**
 * Max Studio tools. The model sends JSON specs only; they are checked in [StudioSession] and drawn by
 * the offline renderer. Studio tools don't touch other apps, so they don't take the screen lock.
 */
class StudioSkill(
    private val session: StudioSession,
    private val library: StudioLibrary,
    private val assets: StudioAssets,
    private val export: StudioExport,
    private val platform: StudioPlatform,
    private val images: ImageMaker? = null,
    private val budget: StudioBudget? = null,
    private val drive: StudioDrive? = null,
    private val sendImage: ((ByteArray) -> Unit)? = null,
    private val note: (String?) -> Unit = { ActivityBridge.tracker?.studio(it) }
) : Skill {
    override val tools = setOf(
        "studio_draw", "studio_edit", "studio_look", "studio_clear", "studio_undo", "studio_scene3d",
        "studio_image", "studio_save", "studio_share", "doc_create", "doc_edit", "doc_export", "doc_open"
    )

    override suspend fun prepare(tool: String, args: JsonObject, userSaid: (String) -> Boolean): Step {
        val a = args.toStringMap()
        return when (tool) {
            "studio_draw" -> show(session.draw(args)) {
                val n = (session.current?.spec?.get("elements") as? JsonArray)?.size ?: 0
                ToolResult.done("Drawing $n shapes in Studio. When it finishes, call studio_look once and fix anything off with studio_edit.", ids())
            }

            "studio_scene3d" -> show(session.scene(args)) {
                val n = (session.current?.spec?.get("objects") as? JsonArray)?.size ?: 0
                ToolResult.done("Building $n objects in Studio. The user can rotate the scene with a finger.", ids())
            }

            "doc_create" -> {
                val kind = a["kind"] ?: return failed("Missing kind: doc, sheet or slides.")
                val title = a["title"]?.take(120) ?: return failed("Missing title.")
                val content = args["content"] as? JsonObject ?: return failed("Missing content.")
                show(session.doc(kind, title, content)) { ToolResult.done("Writing \"$title\" in Studio. Save it with doc_export.") }
            }

            "studio_edit", "doc_edit" -> {
                val result = session.edit(args["ops"] as? JsonArray)
                result.error?.let { return failed(it) }
                note(session.describe())
                Step.Result(ToolResult.done(if (result.changed.isEmpty()) "Done in Studio." else "Changed ${result.changed.joinToString(", ")} in Studio."))
            }

            "studio_clear" -> session.clear()?.let(::failed) ?: Step.Result(ToolResult.done("Studio cleared. studio_undo brings it back."))

            "studio_undo" -> if (session.undo()) Step.Result(ToolResult.done("Undone.")) else failed("Nothing to undo.")

            "studio_look" -> Step.Run { look() }

            "studio_image" -> Step.Run { image(args) }

            "studio_save" -> Step.Run { save(a["format"], share = false) }

            "studio_share" -> Step.Run { save(a["format"], share = true) }

            "doc_export" -> Step.Run { exportDoc(a["format"].orEmpty(), a["to"] ?: "device") }

            "doc_open" -> {
                val name = a["name"] ?: return failed("Missing name.")
                val doc = library.find(name) ?: return failed(notFound(name))
                show(session.load(doc)) { ToolResult.done("Opened \"${doc.title}\" in Studio.") }
            }

            else -> failed("Unknown Studio tool.")
        }
    }

    private fun show(error: String?, ok: () -> ToolResult): Step {
        if (error != null) return failed(error)
        platform.open()
        note(session.describe())
        return Step.Result(ok())
    }

    private fun ids(): JsonObject? {
        val spec = session.current?.spec ?: return null
        val list = (spec["elements"] ?: spec["objects"]) as? JsonArray ?: return null
        return buildJsonObject { put("ids", JsonArray(list.mapNotNull { (it as? JsonObject)?.get("id") }.take(60))) }
    }

    private fun notFound(name: String): String {
        val titles = library.titles().take(5)
        return if (titles.isEmpty()) "No saved Studio work yet." else "No saved Studio work called \"$name\". Saved: ${titles.joinToString(", ")}."
    }

    private suspend fun look(): ToolResult {
        if (session.current == null) return ToolResult.failed("Nothing is open in Studio yet.")
        platform.open()
        val shot = platform.snapshot(LOOK_SIZE, jpeg = true) ?: return ToolResult.failed("Studio isn't showing yet. Try again in a moment.")
        val data = buildJsonObject { put("bytes", shot.size) }
        val send = sendImage ?: return ToolResult.done("Studio snapshot captured.", data)
        send(shot)
        return ToolResult.done("Studio snapshot sent. Check it against what the user asked for and fix anything off.", data)
    }

    private suspend fun image(args: JsonObject): ToolResult {
        val a = args.toStringMap()
        val prompt = a["prompt"]?.trim()?.take(1_000)?.takeIf { it.isNotEmpty() } ?: return ToolResult.failed("Describe the image.")
        val maker = images ?: return ToolResult.failed("Image making isn't set up on this phone.")
        if (budget?.allowed() == false) return ToolResult.failed("The spending limit is reached, so no new images until it resets or the user raises it in Settings › Usage.")
        val aspect = a["aspect"]?.takeIf { it in ASPECTS }
        val editLast = (args["edit_last"] as? JsonPrimitive)?.booleanOrNull == true
        val previous = if (editLast) session.lastImage() ?: return ToolResult.failed("There's no earlier image to change. Make one first.") else null
        session.imagining(prompt, aspect)
        platform.open()
        note("Studio: imagining an image")
        val request = ImageRequest(prompt, aspect, a["style"]?.take(100), previous?.second?.bytes, previous?.second?.mime ?: "image/png")
        return when (val outcome = maker.make(request)) {
            is ImageOutcome.Made -> {
                budget?.spend(maker.pricePhp)
                val bytes = if (outcome.mime == "image/png") ImageInfo.pngWithText(outcome.bytes, "Comment", "Made with AI in Max OS Studio") else outcome.bytes
                val id = assets.put(bytes, outcome.mime)
                session.image(id, prompt.take(60), aspect, ai = true)?.let { return ToolResult.failed(it) }
                note(session.describe())
                ToolResult.done(
                    "The image is ready in Studio. It is AI-made; say so if asked. Use image_ref \"$id\" to put it in a document.",
                    buildJsonObject { put("asset", id) }
                )
            }

            is ImageOutcome.Refused -> {
                session.refused("The image service didn't make this one. Try describing it differently.")
                ToolResult.failed("The image service refused this description (${outcome.reason}). Tell the user plainly and suggest a different description; don't retry the same idea in other words.")
            }

            is ImageOutcome.Failed -> {
                session.refused(outcome.message)
                ToolResult.failed(outcome.message)
            }
        }
    }

    private suspend fun save(requested: String?, share: Boolean): ToolResult {
        val doc = session.current ?: return ToolResult.failed("Nothing is open in Studio yet.")
        val formats = export.formats(doc.kind)
        val format = (requested?.lowercase() ?: formats.first()).let { if (it == "jpg") "jpeg" else it }
        if (format !in formats) return ToolResult.failed("This can be saved as ${formats.joinToString(" or ")}.")
        val ai = doc.kind == StudioKinds.IMAGE && doc.spec["ai"] == JsonPrimitive(true)
        val bytes: ByteArray = when {
            doc.kind == StudioKinds.IMAGE -> session.lastImage()?.second?.bytes

            format == "png" -> {
                platform.open()
                platform.snapshot(SAVE_SIZE, jpeg = false)
            }

            format == "glb" -> {
                platform.open()
                platform.exportGlb()
            }

            else -> export.bytes(doc, format)
        } ?: return ToolResult.failed("Studio couldn't make the file. Open Studio and try again.")
        val pngAsset = if (format == "png" && doc.kind != StudioKinds.IMAGE) assets.put(bytes, "image/png") else null
        library.save(doc)
        val imageFormat = if (doc.kind == StudioKinds.IMAGE && session.lastImage()?.second?.mime == "image/jpeg") "jpeg" else format
        val file = export.file(doc, imageFormat, bytes, ai)
        val data = buildJsonObject {
            put("file", file.name)
            pngAsset?.let { put("asset", it) }
        }
        return if (share) {
            if (platform.share(file)) ToolResult.done("The share sheet is open; the user picks where it goes.", data) else ToolResult.failed("Couldn't open the share sheet.")
        } else {
            val where = platform.save(file) ?: return ToolResult.failed("Couldn't save the file.")
            ToolResult.done("Saved \"${file.name}\" to $where.", data)
        }
    }

    private suspend fun exportDoc(format: String, to: String): ToolResult {
        val doc = session.current?.takeIf { it.kind in StudioKinds.DOCS } ?: return ToolResult.failed("Open or create a document, sheet or deck first.")
        val formats = export.formats(doc.kind)
        if (format !in formats) return ToolResult.failed("A ${doc.kind} can be saved as ${formats.joinToString(", ")}.")
        val bytes = export.bytes(doc, format) ?: return ToolResult.failed("Couldn't make the $format file.")
        library.save(doc)
        val file = export.file(doc, format, bytes)
        if (to == "drive") {
            val upload = drive ?: return ToolResult.failed("Google isn't connected. Connect it in Settings › Connections.")
            val link = try {
                upload.upload(file, StudioExport.googleType(format))
            } catch (e: java.io.IOException) {
                return ToolResult.failed(e.message ?: "Couldn't save to Google Drive.")
            }
            val kind = when (StudioExport.googleType(format)) {
                "application/vnd.google-apps.document" -> "a Google Doc"
                "application/vnd.google-apps.spreadsheet" -> "a Google Sheet"
                "application/vnd.google-apps.presentation" -> "Google Slides"
                else -> "a file"
            }
            return ToolResult.done("Saved \"${doc.title}\" to Google Drive as $kind.", buildJsonObject { link?.let { put("link", it) } })
        }
        val where = platform.save(file) ?: return ToolResult.failed("Couldn't save the file.")
        return ToolResult.done("Saved \"${file.name}\" to $where.", buildJsonObject { put("file", file.name) })
    }

    private companion object {
        const val LOOK_SIZE = 1024
        const val SAVE_SIZE = 2048
        val ASPECTS = setOf("1:1", "3:4", "4:3", "9:16", "16:9")
    }
}
