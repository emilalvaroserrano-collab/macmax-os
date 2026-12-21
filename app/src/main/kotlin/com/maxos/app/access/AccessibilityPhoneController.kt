package com.maxos.app.access

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
import android.view.accessibility.AccessibilityWindowInfo
import com.maxos.app.agent.ActionOutcome
import com.maxos.app.agent.PhoneController
import com.maxos.app.agent.SensitiveFields
import com.maxos.app.agent.TargetInfo
import com.maxos.app.agent.TypeRequest
import com.maxos.app.core.DiagLog
import com.maxos.app.coworkers.FieldFinder
import com.maxos.app.coworkers.FieldKind
import com.maxos.app.coworkers.Resolution
import com.maxos.app.coworkers.ScreenContext
import com.maxos.app.coworkers.ScreenFormatter
import com.maxos.app.coworkers.ScreenRead
import com.maxos.app.coworkers.SettleWatcher
import com.maxos.app.coworkers.UiNode
import com.maxos.app.coworkers.WindowContext
import com.maxos.app.overlay.ActionTrail
import com.maxos.app.overlay.NoTrail
import com.maxos.app.overlay.OrbOverlay
import com.maxos.app.overlay.TrailMath
import com.maxos.app.storage.MemoryStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** ScreenReader + Actuator on the real accessibility tree (§5.1, §5.2). */
class AccessibilityPhoneController(
    private val service: AccessibilityService,
    private val settle: SettleWatcher,
    orb: () -> OrbOverlay?,
    private val powerInput: () -> PowerInput?,
    private val trail: ActionTrail = NoTrail
) : PhoneController {
    private val gestures = TouchGestures(service, orb, ::screenBox)
    private val typer = TextTyper(service, ::power)
    private val installed by lazy { InstalledApps.get(service) }
    override val maps get() = installed.maps

    @Volatile private var last: ScreenRead? = null

    /** Screen pixels per pixel of the last screenshot the model saw. */
    @Volatile var shotScale = 1f

    /** The action trail is hidden while a screenshot or screen share frame is taken (A3). */
    fun setTrailVisible(visible: Boolean) {
        trail.setVisible(visible)
        (service as? MaxOsAccessibilityService)?.showChip(visible)
    }

    private fun tree(): UiNode? {
        val windows = service.windows.orEmpty().filter {
            it.type != AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY && it.type != AccessibilityWindowInfo.TYPE_INPUT_METHOD
        }
        val main = windows.firstOrNull { it.isActive } ?: windows.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
        val root = main?.root ?: service.rootInActiveWindow ?: return null
        return NodeAdapter.convert(root)
    }

    /** Last resort after every accessibility way failed. Checked again here: the app may have changed since the guard looked. */
    private fun power(): PowerInput? {
        val pkg = tree()?.packageName ?: return null
        return if (SensitiveApps.isSensitive(pkg) || pkg == service.packageName) null else powerInput()
    }

    private fun screenBox() = bounds().let { Box(0f, 0f, it.width().toFloat(), it.height().toFloat()) }

    private fun bounds(): Rect = if (Build.VERSION.SDK_INT >= 30) {
        service.getSystemService(android.view.WindowManager::class.java).maximumWindowMetrics.bounds
    } else {
        service.resources.displayMetrics.let { Rect(0, 0, it.widthPixels, it.heightPixels) }
    }

    override suspend fun readScreen(interactiveOnly: Boolean) = snapshot(interactiveOnly).also { last = it }
    override suspend fun peekScreen() = snapshot(false)

    private suspend fun snapshot(interactiveOnly: Boolean): ScreenRead = withContext(Dispatchers.Default) {
        val root = tree()
        val read = when {
            root == null -> ScreenRead.SECURE

            root.packageName == service.packageName -> {
                val text = "APP " + service.packageName + "\nMax OS is open. Open the requested app first."
                ScreenRead(text, emptyMap(), text.hashCode(), false, root.packageName)
            }

            SensitiveApps.isSensitive(root.packageName) -> ScreenRead.SECURE.copy(packageName = root.packageName)

            else -> ScreenFormatter.format(root, interactiveOnly = interactiveOnly).copy(window = windowContext(root))
        }
        val pkg = read.packageName ?: return@withContext read
        if (read.secure || interactiveOnly || pkg == service.packageName) return@withContext read
        val version = installed.version(pkg) ?: return@withContext read
        val activity = (service as? MaxOsAccessibilityService)?.currentActivity?.takeIf { it.first == pkg }?.second.orEmpty()
        val hash = maps.recordScreen(pkg, version, read, activity) ?: return@withContext read
        read.copy(mapId = hash, navigationHint = maps.hint(pkg, hash))
    }

    @Suppress("DEPRECATION")
    private fun windowContext(root: UiNode): WindowContext {
        val node = root.handle as AccessibilityNodeInfo
        val display = service.getSystemService(android.view.WindowManager::class.java).defaultDisplay
        val id = if (Build.VERSION.SDK_INT >= 33) node.window?.displayId ?: display.displayId else display.displayId
        val size = bounds()
        val keyboard = service.windows.orEmpty().any { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
        return WindowContext(node.windowId, id, display.rotation, size.width(), size.height(), keyboard)
    }

    /** Ids come from the last read; visible text is looked up on the current screen. */
    private suspend fun find(target: String): Resolution {
        val read = last
        if (read != null && ID.matches(target.trim())) {
            val r = ScreenFormatter.resolve(target, read.index)
            if (r is Resolution.Found && (r.node.handle as? AccessibilityNodeInfo)?.refresh() == true) return r
            return Resolution.NotFound
        }
        return ScreenFormatter.resolve(target, readScreen(false).index)
    }

    private fun info(n: UiNode, id: String? = null) = TargetInfo(
        n.label,
        n.packageName,
        n.password || (n.editable && SensitiveFields.matches(n.hint, n.viewId?.substringAfter('/'))),
        SensitiveApps.isSensitive(n.packageName),
        id
    )

    private suspend fun screenInfo(label: String = ""): TargetInfo {
        val pkg = withContext(Dispatchers.Default) { tree()?.packageName } ?: return TargetInfo(label, null, false, true)
        return TargetInfo(label, pkg, false, SensitiveApps.isSensitive(pkg))
    }

    override suspend fun inspect(target: String?): TargetInfo? {
        if (target != null) {
            point(target)?.let { (x, y) -> return inspectAt(x, y) }
            val r = find(target)
            if (r is Resolution.Found) return info(r.node)
        }
        return screenInfo()
    }

    /** A place to type: a node, or ([node] null) an editor that has the cursor but isn't in the tree. */
    private class Field(val id: String?, val ui: UiNode?, val node: AccessibilityNodeInfo?, val label: String, val packageName: String?, val secret: Boolean)

    private fun UiNode.asField(id: String?, read: ScreenRead): Field {
        val name = hint ?: FieldFinder.labelFor(this, read.index.values) ?: label.takeUnless { password }.orEmpty()
        val secret = password || (editable && SensitiveFields.matches(name, hint, viewId?.substringAfter('/')))
        return Field(id, this, handle as? AccessibilityNodeInfo, name, packageName, secret)
    }

    /** One order for both the safety check and the typing, so they always mean the same field (§3.1 of the full control spec). */
    private suspend fun textField(target: String?, words: String): Pair<Field?, Resolution> {
        val read = if (target != null && ID.matches(target.trim())) last ?: readScreen(false) else readScreen(false)
        if (target != null) {
            val r = FieldFinder.resolve(target, read.index, textOnly = true)
            if (r !is Resolution.Found) return null to r
            if ((r.node.handle as? AccessibilityNodeInfo)?.refresh() != true) return null to Resolution.NotFound
            return r.node.asField(r.id, read) to r
        }
        typer.focused()?.let { f ->
            val known = read.index.entries.firstOrNull { it.value.handle == f }
            val ui = known?.value ?: NodeAdapter.convert(f)
            return ui.asField(known?.key, read) to Resolution.NotFound
        }
        val editable = read.index.entries.filter { it.value.editable }
        val pick = editable.singleOrNull()?.toPair() ?: FieldFinder.fromWords(words, read.index)
        pick?.let { (id, n) -> return n.asField(id, read) to Resolution.NotFound }
        if (editable.isEmpty()) {
            typer.hiddenEditor()?.let { e -> return Field(null, null, null, e.hint, e.packageName, e.password || SensitiveFields.matches(e.hint)) to Resolution.NotFound }
        }
        return null to Resolution.NotFound
    }

    override suspend fun inspectField(target: String?, userWords: String, anyControl: Boolean): TargetInfo? {
        if (!anyControl) {
            val f = textField(target, userWords).first ?: return screenInfo()
            return TargetInfo(f.label, f.packageName, f.secret, SensitiveApps.isSensitive(f.packageName), f.id, FieldKind.TEXT)
        }
        val read = readScreen(false)
        val r = FieldFinder.resolve(target.orEmpty(), read.index, textOnly = false)
        if (r !is Resolution.Found) return screenInfo()
        val f = r.node.asField(r.id, read)
        return TargetInfo(f.label, f.packageName, f.secret, SensitiveApps.isSensitive(f.packageName), r.id, FieldFinder.kind(r.node))
    }

    override suspend fun findSubmit(): TargetInfo? {
        val read = readScreen(false)
        return submitButton(read, FORM_BUTTONS)?.let { (id, n) -> info(n, id) }
    }

    private fun submitButton(read: ScreenRead, names: List<String>): Pair<String, UiNode>? = names.firstNotNullOfOrNull { name ->
        read.index.entries.filter { (_, n) -> n.clickable && !n.editable && n.label.trim().equals(name, ignoreCase = true) }.maxByOrNull { it.value.bottom }?.toPair()
    }

    override suspend fun inspectAt(x: Int, y: Int): TargetInfo? = withContext(Dispatchers.Default) {
        val root = tree() ?: return@withContext TargetInfo("", null, false, true)
        val px = (x * shotScale).toInt()
        val py = (y * shotScale).toInt()
        var label = ""
        var password = false
        var pkg = root.packageName

        // Deepest labelled node under the point wins.
        fun walk(n: UiNode) {
            if (!n.visible) return
            if (px in n.left until n.right && py in n.top until n.bottom) {
                if (n.label.isNotEmpty()) label = n.label
                if (n.password) password = true
                if (n.packageName.isNotEmpty()) pkg = n.packageName
            }
            n.children.forEach(::walk)
        }
        walk(root)
        TargetInfo(label, pkg, password, SensitiveApps.isSensitive(pkg))
    }

    private suspend fun after(summary: String): ActionOutcome {
        delay(80) // let the first event arrive
        settle.awaitSettled(quietMs = 100, maxMs = 1500)
        return ActionOutcome(true, summary, screenAfter = readScreen(false).text)
    }

    private fun notFound(target: String, r: Resolution) = when (r) {
        is Resolution.Ambiguous -> ActionOutcome(false, "Several things match \"$target\". Pick one by id.", r.candidates)
        else -> ActionOutcome(false, "\"$target\" isn't on the screen now. Call read_screen again.")
    }

    /** The trail animation suspends. Its destination may no longer be safe when it ends. */
    private suspend fun reachCurrent(at: Pt, outline: Box?): Boolean {
        val before = ScreenContext(peekScreen())
        trail.reach(at, outline)
        return before.matches(peekScreen())
    }

    private fun changed() = ActionOutcome(false, "The screen changed before the gesture. Read the current screen.")

    override suspend fun tap(target: String, long: Boolean): ActionOutcome {
        val r = find(target)
        if (r !is Resolution.Found) return notFound(target, r)
        val node = r.node.handle as? AccessibilityNodeInfo ?: return notFound(target, Resolution.NotFound)
        val name = r.node.label.ifEmpty { r.id }
        val at = center(node)
        if (!reachCurrent(at, boxOf(node)) || !node.refresh() || center(node) != at) return changed()
        val ok = click(node, long)
        if (ok) trail.press(at, if (long) LONG_MS else 0)
        return if (ok) after("Tapped \"$name\".") else ActionOutcome(false, "The tap on \"$name\" didn't go through.")
    }

    private suspend fun click(node: AccessibilityNodeInfo, long: Boolean = false): Boolean {
        val action = if (long) AccessibilityNodeInfo.ACTION_LONG_CLICK else AccessibilityNodeInfo.ACTION_CLICK
        var n: AccessibilityNodeInfo? = node
        while (n != null) {
            if ((if (long) n.isLongClickable else n.isClickable) && n.performAction(action)) {
                DiagLog.log { "tap: CLICK=true" }
                return true
            }
            n = n.parent
        }
        return press(center(node), if (long) LONG_MS else TAP_MS)
    }

    private suspend fun press(at: Pt, ms: Long): Boolean {
        val touched = gestures.press(at, ms)
        val shell = !touched && ms < LONG_MS && power()?.tap(at) == true
        DiagLog.log { "tap: CLICK=false GESTURE=$touched POWER=$shell" }
        return touched || shell
    }

    private fun center(n: AccessibilityNodeInfo) = Rect().also(n::getBoundsInScreen).let { Pt(it.exactCenterX(), it.exactCenterY()) }

    private fun boxOf(n: AccessibilityNodeInfo) = Rect().also(n::getBoundsInScreen).let { Box(it.left.toFloat(), it.top.toFloat(), it.right.toFloat(), it.bottom.toFloat()) }

    private fun point(target: String): Pair<Int, Int>? = POINT.matchEntire(target)?.destructured?.let { (x, y) -> x.toInt() to y.toInt() }

    /** A place to touch: its screen point, and the box to outline. */
    private class Spot(val at: Pt, val box: Box?)

    /** Screen position of an id, visible text or "x,y" in last-screenshot pixels. */
    private suspend fun spot(target: String): Pair<Spot?, ActionOutcome?> {
        point(target)?.let { (x, y) ->
            val at = Pt(x * shotScale, y * shotScale)
            return Spot(at, Box(at.x - 24f, at.y - 24f, at.x + 24f, at.y + 24f)) to null
        }
        val r = find(target)
        if (r !is Resolution.Found) return null to notFound(target, r)
        val node = r.node.handle as? AccessibilityNodeInfo
        val at = node?.let(::center) ?: Pt(r.node.centerX.toFloat(), r.node.centerY.toFloat())
        val box = node?.let(::boxOf) ?: Box(r.node.left.toFloat(), r.node.top.toFloat(), r.node.right.toFloat(), r.node.bottom.toFloat())
        return Spot(at, box) to null
    }

    override suspend fun tapXy(x: Int, y: Int): ActionOutcome {
        val at = Pt(x * shotScale, y * shotScale)
        if (!reachCurrent(at, Box(at.x - 24f, at.y - 24f, at.x + 24f, at.y + 24f))) return changed()
        return if (press(at, TAP_MS)) {
            trail.press(at)
            after("Tapped the spot.")
        } else {
            ActionOutcome(false, "The tap didn't go through.")
        }
    }

    override suspend fun doubleTap(target: String): ActionOutcome = touch(target, "Double-tapped.") { gestures.doubleTap(it) }

    override suspend fun longPress(target: String, ms: Long): ActionOutcome = touch(target, "Long-pressed.") { gestures.press(it, ms) }

    private suspend fun touch(target: String, done: String, act: suspend (Pt) -> Boolean): ActionOutcome {
        val (spot, problem) = spot(target)
        if (spot == null) return problem ?: notFound(target, Resolution.NotFound)
        if (!reachCurrent(spot.at, spot.box)) return changed()
        val ok = act(spot.at)
        DiagLog.log { "touch: GESTURE=$ok" }
        if (!ok) return ActionOutcome(false, "Android cancelled the touch. Try again.")
        trail.press(spot.at)
        return after(done)
    }

    override suspend fun swipe(from: String, to: String, ms: Long) = stroke(from, to, ms, "Swiped.") { a, b ->
        gestures.move(listOf(a to b), ms) || power()?.swipe(a, b, ms) == true
    }

    override suspend fun drag(from: String, to: String, holdMs: Long) = stroke(from, to, DRAG_MS + holdMs, "Dragged.") { a, b ->
        gestures.move(listOf(a to b), DRAG_MS, holdMs, REST_MS) || power()?.drag(a, b, DRAG_MS + holdMs) == true
    }

    private suspend fun stroke(from: String, to: String, ms: Long, done: String, act: suspend (Pt, Pt) -> Boolean): ActionOutcome {
        val (a, problemA) = spot(from)
        if (a == null) return problemA ?: notFound(from, Resolution.NotFound)
        val (b, problemB) = spot(to)
        if (b == null) return problemB ?: notFound(to, Resolution.NotFound)
        if (!reachCurrent(a.at, a.box)) return changed()
        val before = layout(readScreen(false))
        val ok = coroutineScope {
            launch { trail.stroke(TrailMath.curve(a.at, b.at), ms) }
            act(a.at, b.at)
        }
        DiagLog.log { "stroke: ok=$ok" }
        if (!ok) return ActionOutcome(false, "Android cancelled the gesture. Try again.")
        val o = after(done)
        return if (last?.let(::layout) == before) o.copy(summary = "$done The listed elements didn't move; use look_at_screen to see whether it worked.") else o
    }

    override suspend fun pinch(target: String?, direction: String): ActionOutcome {
        if (direction !in setOf("in", "out")) return ActionOutcome(false, "Unknown direction $direction. Use in or out.")
        val screen = screenBox()
        val (spot, problem) = if (target == null) Pair(Spot(Pt(screen.right / 2, screen.bottom / 2), null), null) else spot(target)
        if (spot == null) return problem ?: ActionOutcome(false, "Nothing to pinch.")
        if (!reachCurrent(spot.at, spot.box)) return changed()
        val ok = gestures.move(Strokes.pinch(direction, spot.at, minOf(screen.right, screen.bottom)), PINCH_MS)
        DiagLog.log { "pinch $direction: ok=$ok" }
        if (ok) trail.press(spot.at)
        return if (ok) after("Zoomed $direction.") else ActionOutcome(false, "Android cancelled the gesture. Try again.")
    }

    override suspend fun draw(points: List<Pt>, durationMs: Long): ActionOutcome {
        if (points.size !in 2..MAX_POINTS) return ActionOutcome(false, "A drawing needs between 2 and $MAX_POINTS points.")
        val screenPts = points.map { Pt(it.x * shotScale, it.y * shotScale) }
        val ms = durationMs.coerceIn(50, DRAW_MAX_MS)
        if (!reachCurrent(screenPts.first(), null)) return changed()
        val ok = coroutineScope {
            launch { trail.stroke(screenPts, ms) }
            gestures.path(screenPts, ms)
        }
        DiagLog.log { "draw pts=${points.size}: ok=$ok" }
        return if (ok) after("Drew the stroke.") else ActionOutcome(false, "Android cancelled the stroke. Try again.")
    }

    override suspend fun typeText(r: TypeRequest): ActionOutcome {
        val (field, found) = textField(r.target, r.userWords)
        if (field == null) return noField(r.target, found)
        if (field.secret && !r.secretOk) return ActionOutcome(false, "That field is for a password, code or card, so the user has to agree first.")
        val at = field.node?.let { runCatching { center(it) }.getOrNull() }
        if (at != null) trail.reach(at, field.node?.let { runCatching { boxOf(it) }.getOrNull() })
        trail.typing(at, "Typing")
        val node = field.node?.let { typer.focus(it) }
        if (node?.isPassword == true && !r.secretOk) return ActionOutcome(false, "That opened a password field, so nothing was typed.")
        if (!typer.type(node, r.text, r.clearFirst)) {
            return ActionOutcome(false, "That field didn't accept text, not directly, as a keyboard, or by pasting.", screenAfter = readScreen(false).text)
        }
        if (!r.submit) return after("Typed.")
        if (typer.submit(node)) return after("Typed and submitted.")
        val (id, button) = submitButton(readScreen(false), KEYBOARD_BUTTONS) ?: return ActionOutcome(false, "Typed it, but this field has no enter key and no send or search button is visible. Nothing was submitted.", screenAfter = last?.text)
        if (r.mayPress?.invoke(button.label, button.packageName) != true) {
            return ActionOutcome(false, "Typed it, but it isn't submitted yet. Tap $id to finish.", screenAfter = last?.text)
        }
        val pressed = (button.handle as? AccessibilityNodeInfo)?.let { click(it) } == true
        return if (pressed) after("Typed and submitted.") else ActionOutcome(false, "Typed it, but the button to submit didn't react.", screenAfter = last?.text)
    }

    private fun noField(target: String?, r: Resolution): ActionOutcome {
        val fields = last?.index?.let(FieldFinder::textFields).orEmpty()
        return when {
            r is Resolution.Ambiguous -> ActionOutcome(false, "Several fields match \"$target\". Pick one by id.", r.candidates)
            fields.isEmpty() -> ActionOutcome(false, "There is no text field on this screen. Open or tap the one you need first; search often hides behind an icon.", screenAfter = last?.text)
            target != null -> ActionOutcome(false, "No text field is called \"$target\". Pick one by id.", fields)
            else -> ActionOutcome(false, "There are several text fields. Give one as target.", fields)
        }
    }

    override suspend fun pressKey(key: String): ActionOutcome = withContext(Dispatchers.Default) { typer.press(key) }
        ?.let { ActionOutcome(false, it) } ?: after("Pressed $key.")

    override suspend fun fillField(field: String, value: String, secretOk: Boolean): ActionOutcome {
        val read = readScreen(false)
        val r = FieldFinder.resolve(field, read.index, textOnly = false)
        if (r is Resolution.Ambiguous) return ActionOutcome(false, "Several fields match.", r.candidates)
        if (r !is Resolution.Found) return ActionOutcome(false, "Not on the screen.")
        val node = r.node.handle as? AccessibilityNodeInfo ?: return ActionOutcome(false, "Not on the screen.")
        if (!node.isVisibleToUser || !node.isEnabled) return ActionOutcome(false, "It's switched off right now.")
        return when (FieldFinder.kind(r.node)) {
            FieldKind.TEXT -> {
                if (r.node.asField(r.id, read).secret && !secretOk) return ActionOutcome(false, "It's for a password, code or card, so the user has to agree first.")
                if (typer.type(typer.focus(node), value, clearFirst = true)) ActionOutcome(true, "Filled.") else ActionOutcome(false, "It didn't accept text.")
            }

            FieldKind.TOGGLE -> toggle(node, value)

            FieldKind.CHOICE -> choose(node, value)

            FieldKind.PICKER -> {
                click(node)
                ActionOutcome(false, "Opened the picker; the user has to choose the date or time.")
            }

            FieldKind.OTHER -> ActionOutcome(false, "That isn't something to fill in.")
        }
    }

    private suspend fun toggle(node: AccessibilityNodeInfo, value: String): ActionOutcome {
        val want = when (value.lowercase().trim()) {
            "true", "on", "yes", "1", "checked" -> true
            "false", "off", "no", "0", "unchecked" -> false
            else -> return ActionOutcome(false, "It's a switch; give true or false.")
        }

        @Suppress("DEPRECATION")
        fun state() = node.refresh() && node.isChecked
        if (state() == want) return ActionOutcome(true, "Already set.")
        if (!click(node)) return ActionOutcome(false, "It didn't react.")
        withTimeoutOrNull(1_000) { while (state() != want) delay(60) } ?: return ActionOutcome(false, if (want) "It didn't switch on." else "It didn't switch off.")
        return ActionOutcome(true, "Set.")
    }

    private suspend fun choose(node: AccessibilityNodeInfo, value: String): ActionOutcome {
        fun option(read: ScreenRead) = read.index.values.firstOrNull { !it.editable && it.label.equals(value, true) && it.handle != node }
        val before = readScreen(false)
        if (!click(node)) return ActionOutcome(false, "It didn't open.")
        var pick = withTimeoutOrNull(1_500) {
            while (layout(readScreen(false)) == layout(before)) delay(80)
            settle.awaitSettled(maxMs = 800)
            option(readScreen(false))
        }
        if (pick == null && typer.focused()?.let { typer.type(it, value, clearFirst = true) } == true) {
            // A list you can filter by typing.
            settle.awaitSettled(maxMs = 1_000)
            pick = option(readScreen(false))
        }
        repeat(3) { if (pick == null && move("down", null, PAGE)) pick = option(readScreen(false)) }
        val target = pick?.handle as? AccessibilityNodeInfo
        if (target != null && click(target)) {
            settle.awaitSettled(maxMs = 1_000)
            return ActionOutcome(true, "Chosen.")
        }
        if (layout(readScreen(false)) != layout(before)) service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
        settle.awaitSettled(maxMs = 800)
        return ActionOutcome(false, "That option isn't in the list.")
    }

    /** What is where. Unlike the text of a read, it also changes when a list moves by a little. */
    private fun layout(r: ScreenRead): Int = r.index.values.map { Triple(it.label, it.left, it.top) }.hashCode()

    /** One scroll step; true if something moved. */
    private suspend fun move(direction: String, target: String?, share: Float): Boolean {
        val before = readScreen(false)
        val was = layout(before)
        suspend fun moved(): Boolean {
            delay(120)
            settle.awaitSettled(maxMs = 1_500)
            return layout(readScreen(false)) != was
        }
        val node = container(direction, target, before)
        val info = node?.handle as? AccessibilityNodeInfo
        var path = ""
        if (share >= PAGE) {
            var n = info
            while (n != null) {
                for (a in scrollActions(n, direction)) {
                    val ok = n.performAction(a.id)
                    val worked = ok && moved()
                    path += " ${if (a.id == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD || a.id == AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD) "FORWARD" else "DIRECTION"}=$worked"
                    if (worked) return true.also { DiagLog.log { "scroll $direction:$path" } }
                }
                // Only climb from something the model pointed at.
                n = if (target == null) null else n.parent
            }
        }
        val box = node?.let { Box(it.left.toFloat(), it.top.toFloat(), it.right.toFloat(), it.bottom.toFloat()) } ?: screenBox()
        val line = Strokes.scroll(direction, box, screenBox(), service.resources.displayMetrics.density, share)
        var swiped = false
        if (line != null) {
            swiped = coroutineScope {
                launch { trail.stroke(listOf(line.first, line.second), SWIPE_MS) }
                gestures.move(listOf(line), SWIPE_MS, restMs = 40)
            } && moved()
        }
        val shell = !swiped && line != null && power()?.swipe(line.first, line.second, SWIPE_MS) == true && moved()
        DiagLog.log { "scroll $direction:$path SWIPE=$swiped POWER=$shell" }
        return swiped || shell
    }

    private fun container(direction: String, target: String?, read: ScreenRead): UiNode? {
        if (target != null) return (ScreenFormatter.resolve(target, read.index) as? Resolution.Found)?.node
        val lists = read.index.values.filter { it.scrollable }
        fun can(n: UiNode) = (n.handle as? AccessibilityNodeInfo)?.let { scrollActions(it, direction).isNotEmpty() } == true
        return lists.filter(::can).maxByOrNull { it.area } ?: lists.maxByOrNull { it.area }
    }

    private fun scrollActions(n: AccessibilityNodeInfo, direction: String): List<AccessibilityAction> {
        val exact = when (direction) {
            "down" -> AccessibilityAction.ACTION_SCROLL_DOWN
            "up" -> AccessibilityAction.ACTION_SCROLL_UP
            "left" -> AccessibilityAction.ACTION_SCROLL_LEFT
            else -> AccessibilityAction.ACTION_SCROLL_RIGHT
        }
        val offered = n.actionList
        val along = setOf(AccessibilityAction.ACTION_SCROLL_DOWN, AccessibilityAction.ACTION_SCROLL_UP)
        val across = setOf(AccessibilityAction.ACTION_SCROLL_LEFT, AccessibilityAction.ACTION_SCROLL_RIGHT)
        val vertical = direction == "down" || direction == "up"
        // "Forward" in a pager or carousel would turn the page instead.
        val name = n.className?.toString().orEmpty()
        val otherWay = if (vertical) (offered.any { it in across } && offered.none { it in along }) || "Pager" in name || "Horizontal" in name else offered.any { it in along } && offered.none { it in across }
        val plain = if (direction == "down" || direction == "right") AccessibilityAction.ACTION_SCROLL_FORWARD else AccessibilityAction.ACTION_SCROLL_BACKWARD
        return listOfNotNull(exact.takeIf { it in offered }, plain.takeIf { it in offered && !otherWay })
    }

    override suspend fun scroll(direction: String, target: String?, amount: String): ActionOutcome {
        if (direction !in DIRECTIONS) return ActionOutcome(false, "Unknown direction $direction.")
        if (target != null) ScreenFormatter.resolve(target, readScreen(false).index).let { if (it !is Resolution.Found) return notFound(target, it) }
        val share = if (amount == "small") SMALL else PAGE
        var steps = 0
        val limit = if (amount == "to_end") MAX_STEPS else 1
        withTimeoutOrNull(LONG_SCROLL_MS) { while (steps < limit && move(direction, target, share)) steps++ }
        val text = readScreen(false).text
        val summary = when {
            steps == 0 -> "Nothing moved; that's the end of this screen, or it doesn't scroll."
            amount == "to_end" && steps == limit -> "Scrolled $direction a long way; there may be more."
            amount == "to_end" -> "Scrolled $direction to the end."
            else -> "Scrolled $direction."
        }
        return ActionOutcome(true, summary, screenAfter = text)
    }

    override suspend fun scrollUntil(text: String, direction: String, max: Int): ActionOutcome {
        if (direction !in DIRECTIONS) return ActionOutcome(false, "Unknown direction $direction.")
        fun ScreenRead.has() = index.values.any { it.label.contains(text, ignoreCase = true) }
        if (readScreen(false).has()) return ActionOutcome(true, "It's on the screen.", screenAfter = last?.text)
        var end = false
        var steps = 0
        withTimeoutOrNull(LONG_SCROLL_MS) {
            while (steps < max && !end) {
                end = !move(direction, null, PAGE)
                steps++
                if (last?.has() == true) break
            }
        }
        val found = readScreen(false).has()
        return when {
            found -> ActionOutcome(true, "Found it.", screenAfter = last?.text)
            end -> ActionOutcome(false, "Scrolled $direction to the end and it isn't there.", screenAfter = last?.text)
            else -> ActionOutcome(false, "Not found after $steps scrolls; there is more. Call scroll_until again to go on.", screenAfter = last?.text)
        }
    }

    override suspend fun go(action: String): ActionOutcome {
        if (action in LauncherGesture.actions) return moveLauncher(action)
        val id = when (action) {
            "back" -> AccessibilityService.GLOBAL_ACTION_BACK
            "home" -> AccessibilityService.GLOBAL_ACTION_HOME
            "recents" -> AccessibilityService.GLOBAL_ACTION_RECENTS
            "notifications" -> AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS
            "quick_settings" -> AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS
            else -> return ActionOutcome(false, "Unknown action $action.")
        }
        return if (service.performGlobalAction(id)) after("Done: $action.") else ActionOutcome(false, "The phone refused $action.")
    }

    private suspend fun moveLauncher(action: String): ActionOutcome {
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val pkg = service.packageManager.resolveActivity(home, 0)?.activityInfo?.packageName
            ?: return ActionOutcome(false, "No default launcher. Use list_apps and open_app.")
        if (peekScreen().packageName != pkg) {
            if (!service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)) return ActionOutcome(false, "Couldn't reach Home.")
            withTimeoutOrNull(2000) { while (peekScreen().packageName != pkg) delay(80) }
            settle.awaitSettled(quietMs = 150, maxMs = 800)
        }
        val before = peekScreen()
        if (before.secure || before.packageName != pkg) return ActionOutcome(false, "Home isn't visible. Use list_apps and open_app.")
        val bounds = bounds()
        val (from, to) = LauncherGesture.points(action, bounds.width(), bounds.height())
        trail.reach(from, null)
        val current = peekScreen()
        if (current.secure || current.packageName != pkg) return ActionOutcome(false, "Home changed. No gesture made.")
        val moved = coroutineScope {
            launch { trail.stroke(listOf(from, to), 350) }
            gestures.move(listOf(from to to), 350)
        }
        if (!moved) return ActionOutcome(false, "The launcher refused the gesture. Use list_apps and open_app.")
        val result = after("Moved on the launcher.")
        if (last?.hash == before.hash || last?.packageName != pkg) {
            return ActionOutcome(false, "Couldn't verify that launcher view. Use list_apps and open_app.")
        }
        return result
    }

    override suspend fun openApp(name: String) = openApp(name, null, null)

    override suspend fun openApp(name: String, screen: String?, query: String?): ActionOutcome {
        val pm = service.packageManager
        val apps = installed.live()
        val hits = apps.find(name)
        if (hits.isEmpty()) return ActionOutcome(false, "No app called $name is installed.")
        if (hits.size > 1) return ActionOutcome(false, "Several apps match $name. Ask which one.", hits.take(5).map { it.label })
        val app = hits.single()
        val intent = pm.getLaunchIntentForPackage(app.packageName) ?: return ActionOutcome(false, "Couldn't open ${app.label}.")
        if (query != null && (MemoryStore.isSecret(query) || query.length > 300)) return ActionOutcome(false, "Use a short, non-private search.")
        val link = apps.deepLink(app.packageName, screen, query)
        val linked = link != null && runCatching {
            val view = Intent(Intent.ACTION_VIEW, Uri.parse(link.expand(query))).setPackage(app.packageName)
                .addCategory(Intent.CATEGORY_BROWSABLE).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            service.startActivity(view)
        }.isSuccess
        if (!linked) service.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        withTimeoutOrNull(4_000) {
            while (withContext(Dispatchers.Default) { tree()?.packageName } != hits[0].packageName) delay(100)
        } ?: return notInFront(hits[0].label)
        return after(
            when {
                linked -> "Opened ${app.label}. Check the requested screen."
                screen != null || query != null -> "Opened ${app.label} normally. No matching link worked; navigate from this screen."
                else -> "Opened ${app.label}."
            }
        )
    }

    private suspend fun notInFront(app: String): ActionOutcome {
        val read = readScreen(false)
        val why = if (read.secure) "a protected screen or a permission question is in front, and only the user can answer it" else "another screen is in front"
        return ActionOutcome(false, "$app was opened, but $why.", screenAfter = read.text)
    }

    override suspend fun waitFor(text: String?, timeoutMs: Long): ScreenRead {
        if (text == null) {
            settle.awaitSettled(maxMs = timeoutMs)
            return readScreen(false)
        }
        withTimeoutOrNull(timeoutMs) {
            while (!readScreen(false).text.contains(text, ignoreCase = true)) delay(250)
        }
        return readScreen(false)
    }

    override suspend fun settle(maxMs: Long) = settle.awaitSettled(quietMs = 80, maxMs = maxMs)

    private companion object {
        val ID = Regex("n\\d+", RegexOption.IGNORE_CASE)
        val POINT = Regex("\\s*(\\d{1,5})\\s*,\\s*(\\d{1,5})\\s*")
        val DIRECTIONS = setOf("up", "down", "left", "right")
        val KEYBOARD_BUTTONS = listOf("Send", "Search", "Go", "Done", "Next")
        val FORM_BUTTONS = listOf("Submit", "Pay", "Pay now", "Place order", "Send", "Sign up", "Register", "Create account", "Sign in", "Log in", "Continue", "Save", "Done", "Next", "Search")
        const val TAP_MS = 60L
        const val LONG_MS = 600L
        const val SWIPE_MS = 350L
        const val DRAG_MS = 600L
        const val REST_MS = 200L
        const val PINCH_MS = 450L
        const val MAX_POINTS = 64
        const val DRAW_MAX_MS = 8_000L
        const val PAGE = 0.45f
        const val SMALL = 0.2f
        const val MAX_STEPS = 12

        /** Leaves time for the final read inside the router's 15 s. */
        const val LONG_SCROLL_MS = 11_000L
    }
}
