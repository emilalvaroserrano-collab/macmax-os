package com.maxos.app.agent

import com.maxos.app.coworkers.FieldKind
import com.maxos.app.coworkers.ScreenFormatter
import com.maxos.app.coworkers.ScreenRead
import com.maxos.app.coworkers.UiNode
import kotlinx.coroutines.delay

class FakePhone : PhoneController {
    override var maps: com.maxos.app.storage.AppMapStore? = null
    val log = ArrayList<String>()
    var pkg = "com.example"
    var label: String? = null
    var labelFor: (String) -> String? = { null }
    var password = false
    var secure = false
    var slowMs = 0L

    class FakeField(val name: String, val kind: FieldKind = FieldKind.TEXT, val secret: Boolean = false)
    var fields: Map<String, FakeField> = emptyMap()
    var submitLabel: String? = null
    var lastType: TypeRequest? = null
    var active = 0
    var maxActive = 0
    var screen: () -> ScreenRead = {
        // Changes with every action, like a real screen: A6 treats a tap with no change as a failure.
        ScreenFormatter.format(UiNode(packageName = pkg, text = "screen ${log.size}", right = 10, bottom = 10, children = List(4) { UiNode(text = "row $it", right = 5, bottom = 5) }))
    }

    private suspend fun act(s: String): ActionOutcome {
        active++
        maxActive = maxOf(maxActive, active)
        try {
            delay(slowMs)
        } finally {
            active--
        }
        log += s
        return ActionOutcome(true, s)
    }

    override suspend fun readScreen(interactiveOnly: Boolean) = screen()
    override suspend fun inspect(target: String?) = TargetInfo(labelFor(target.orEmpty()) ?: label ?: target.orEmpty(), pkg, password, secure)
    override suspend fun inspectField(target: String?, userWords: String, anyControl: Boolean): TargetInfo? {
        val f = fields[target]
        if (anyControl && f == null && fields.isNotEmpty()) return TargetInfo("", pkg, false, secure)
        return TargetInfo(f?.name ?: label.orEmpty(), pkg, password || f?.secret == true, secure, id = f?.name, kind = f?.kind)
    }
    override suspend fun findSubmit() = submitLabel?.let { TargetInfo(it, pkg, false, secure, id = it) }
    override suspend fun inspectAt(x: Int, y: Int) = TargetInfo(label.orEmpty(), pkg, password, secure)
    override suspend fun tap(target: String, long: Boolean) = act("tap $target")
    override suspend fun tapXy(x: Int, y: Int) = act("tap_xy $x,$y")
    override suspend fun typeText(r: TypeRequest): ActionOutcome {
        lastType = r
        return act("type ${r.text}")
    }
    override suspend fun fillField(field: String, value: String, secretOk: Boolean): ActionOutcome {
        val f = fields[field] ?: return ActionOutcome(false, "Not on the screen.")
        if (f.secret && !secretOk) return ActionOutcome(false, "secret")
        return act("fill $field=$value")
    }
    override suspend fun pressKey(key: String) = act("key $key")
    override suspend fun scroll(direction: String, target: String?, amount: String) = act("scroll $direction $amount")
    override suspend fun scrollUntil(text: String, direction: String, max: Int) = if (fields.isEmpty() || text in fields) act("until $text $direction $max") else ActionOutcome(false, "no")
    override suspend fun swipe(from: String, to: String, ms: Long) = act("swipe $from>$to $ms")
    override suspend fun drag(from: String, to: String, holdMs: Long) = act("drag $from>$to $holdMs")
    override suspend fun doubleTap(target: String) = act("double $target")
    override suspend fun longPress(target: String, ms: Long) = act("long $target $ms")
    override suspend fun pinch(target: String?, direction: String) = act("pinch $direction")
    override suspend fun draw(points: List<com.maxos.app.access.Pt>, durationMs: Long) = act("draw ${points.size}pts $durationMs")
    override suspend fun go(action: String) = act("go $action")
    override suspend fun openApp(name: String) = act("open $name")
    override suspend fun openApp(name: String, screen: String?, query: String?) = act(listOfNotNull("open $name", screen, query).joinToString(" "))
    override suspend fun waitFor(text: String?, timeoutMs: Long) = screen()
}
