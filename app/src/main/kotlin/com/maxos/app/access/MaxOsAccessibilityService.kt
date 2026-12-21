package com.maxos.app.access

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.InputMethod
import android.content.Intent
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.annotation.RequiresApi
import com.maxos.app.agent.ToolResult
import com.maxos.app.core.ActivityBridge
import com.maxos.app.coworkers.Resolution
import com.maxos.app.coworkers.ScreenFormatter
import com.maxos.app.coworkers.SettleWatcher
import com.maxos.app.overlay.ActionTrailOverlay
import com.maxos.app.overlay.OrbOverlay
import com.maxos.app.skills.Gesture
import com.maxos.app.skills.TeachRecorder
import com.maxos.app.storage.AgentSettings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Eyes and hands. Idle unless a session's tools use it. */
class MaxOsAccessibilityService : AccessibilityService() {
    private val settle = SettleWatcher { SystemClock.elapsedRealtime() }
    lateinit var controller: AccessibilityPhoneController
        private set
    lateinit var snapshot: ScreenSnapshot
        private set
    private var overlay: OrbOverlay? = null
    private var trail: ActionTrailOverlay? = null

    /** Name of the app on screen; null on the home screen. */
    @Volatile
    var currentApp: String? = null
        private set

    @Volatile var currentActivity: Pair<String, String>? = null
        private set

    override fun onServiceConnected() {
        val layer = ActionTrailOverlay(this)
        InstalledApps.get(this)
        trail = layer
        setActionTrail(AgentSettings(this).actionTrail)
        controller = AccessibilityPhoneController(this, settle, { overlay }, ::powerInput, layer)
        snapshot = ScreenSnapshot(this, controller)
        overlay = OrbOverlay(this).also { it.show() }
        _instance.value = this
    }

    fun setActionTrail(enabled: Boolean) {
        if (enabled) trail?.show() else trail?.hide()
    }

    /** Power input, if the user switched it on and Shizuku is running. */
    private fun powerInput(): PowerInput? {
        if (!AgentSettings(this).powerInput) return null
        ShizukuPower.connect(this)
        return ShizukuPower.takeIf { it.connected }
    }

    @RequiresApi(33)
    override fun onCreateInputMethod(): InputMethod = MaxInputMethod(this)

    suspend fun annotate(target: String, hint: String): ToolResult {
        val layer = trail ?: return ToolResult.failed("Turn on Action trail to see hints.")
        val read = controller.readScreen(false)
        if (read.secure) return ToolResult.blocked("Can't highlight a protected screen.")
        snapshotRefusal(read.packageName, read.index.values, packageName)?.let { return ToolResult.blocked(it) }
        val match = ScreenFormatter.resolve(target, read.index) as? Resolution.Found
            ?: return ToolResult.failed("Read the screen again and use one visible element id.")
        val n = match.node
        val box = Box(n.left.toFloat(), n.top.toFloat(), n.right.toFloat(), n.bottom.toFloat())
        return if (layer.highlight(box, hint)) ToolResult.done("Highlighted for six seconds. Nothing was pressed.") else ToolResult.failed("The hint layer isn't available.")
    }

    fun clearHint() {
        trail?.clearHint()
        trail?.clear()
    }

    fun setAppVisible(visible: Boolean) {
        overlay?.setAppVisible(visible)
    }

    fun showChip(visible: Boolean) {
        overlay?.showChip(visible)
    }

    fun flashOrb() {
        overlay?.flash()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Our own orb animates constantly; it must not look like screen activity.
        if (event == null || event.packageName == packageName) return
        if (event.eventType != AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED) settle.onEvent()
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED || event.eventType == AccessibilityEvent.TYPE_VIEW_SCROLLED) trail?.clearHint()
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            overlay?.onWindowChanged()
            noteApp(event.packageName?.toString())
            val pkg = event.packageName?.toString()
            currentActivity = pkg?.let { it to event.className?.toString().orEmpty() }
            if (SensitiveApps.isSensitive(pkg)) ActivityBridge.tracker?.privateScreen(true) else ActivityBridge.tracker?.location(pkg)
        }
        if (event.isPassword) ActivityBridge.tracker?.privateScreen(true)
        TeachRecorder.active?.let { record(it, event) }
    }

    private fun noteApp(pkg: String?) {
        if (pkg == homePackage()) {
            currentApp = null
        } else if (pkg != null && packageManager.getLaunchIntentForPackage(pkg) != null) {
            currentApp = appLabel(pkg)
        }
    }

    private fun homePackage() = packageManager.resolveActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0)?.activityInfo?.packageName
    private fun appLabel(pkg: String) = runCatching { packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString() }.getOrDefault(pkg)

    /** The user is showing Max a task: note what they tapped and typed. */
    private fun record(recorder: TeachRecorder, e: AccessibilityEvent) {
        val pkg = e.packageName?.toString() ?: return
        if (pkg == homePackage() || packageManager.getLaunchIntentForPackage(pkg) == null) return
        val app = appLabel(pkg)
        val gesture = when {
            SensitiveApps.isSensitive(pkg) -> Gesture(app, Gesture.Kind.PRIVATE)
            e.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> Gesture(app, Gesture.Kind.TAP)
            e.eventType == AccessibilityEvent.TYPE_VIEW_CLICKED -> Gesture(app, Gesture.Kind.TAP, label(e))
            e.eventType == AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED && e.isPassword -> Gesture(app, Gesture.Kind.PASSWORD)
            e.eventType == AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED -> Gesture(app, Gesture.Kind.TYPE, e.text.joinToString(" "))
            else -> return
        }
        recorder.add(gesture)
    }

    private fun label(e: AccessibilityEvent): String {
        val source = e.source
        return sequenceOf(e.contentDescription, e.text.firstOrNull { !it.isNullOrBlank() }, source?.text, source?.contentDescription)
            .firstOrNull { !it.isNullOrBlank() }?.toString()
            ?: source?.let(::childText).orEmpty()
    }

    private fun childText(n: AccessibilityNodeInfo): String? = (0 until n.childCount).firstNotNullOfOrNull { i ->
        n.getChild(i)?.let { c -> (c.text ?: c.contentDescription)?.toString()?.takeIf { it.isNotBlank() } ?: childText(c) }
    }

    override fun onInterrupt() = Unit

    override fun onUnbind(intent: Intent?): Boolean {
        disconnect()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        disconnect()
        super.onDestroy()
    }

    private fun disconnect() {
        _instance.value = null
        trail?.hide()
        trail = null
        overlay?.hide()
        overlay = null
    }

    companion object {
        private val _instance = MutableStateFlow<MaxOsAccessibilityService?>(null)

        /** Non-null while the user has the service switched on. */
        val instance: StateFlow<MaxOsAccessibilityService?> = _instance
    }
}
