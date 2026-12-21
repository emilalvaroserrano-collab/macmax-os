package com.maxos.app.access

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import com.maxos.app.BuildConfig
import com.maxos.app.core.DiagLog
import kotlin.math.roundToInt
import rikka.shizuku.Shizuku

/** [PowerInput] through the Shizuku app, which the user installs and starts themselves. */
object ShizukuPower : PowerInput {
    enum class Status { NOT_RUNNING, NEEDS_PERMISSION, READY }

    @Volatile private var service: IPowerInput? = null
    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            service = IPowerInput.Stub.asInterface(binder)
            DiagLog.log { "power input connected" }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            service = null
        }
    }

    fun status(): Status = runCatching {
        when {
            !Shizuku.pingBinder() || Shizuku.isPreV11() -> Status.NOT_RUNNING
            Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED -> Status.NEEDS_PERMISSION
            else -> Status.READY
        }
    }.getOrDefault(Status.NOT_RUNNING)

    fun askPermission() {
        runCatching { Shizuku.requestPermission(0) }
    }

    private fun args(context: Context) = Shizuku.UserServiceArgs(ComponentName(context.packageName, PowerService::class.java.name))
        .daemon(false).processNameSuffix("power").version(BuildConfig.VERSION_CODE)

    /** Connects in the background if it can; until then [connected] is false. */
    fun connect(context: Context) {
        if (service == null && status() == Status.READY) runCatching { Shizuku.bindUserService(args(context), connection) }
    }

    fun disconnect(context: Context) {
        if (service != null) runCatching { Shizuku.unbindUserService(args(context), connection, true) }
        service = null
    }

    val connected: Boolean get() = service?.asBinder()?.pingBinder() == true

    private inline fun run(what: String, call: (IPowerInput) -> Boolean): Boolean {
        val ok = runCatching { service?.let(call) }.getOrNull() == true
        DiagLog.log { "power $what=$ok" }
        return ok
    }

    private val Float.px get() = roundToInt()
    override fun tap(at: Pt) = run("tap") { it.tap(at.x.px, at.y.px) }
    override fun swipe(from: Pt, to: Pt, ms: Long) = run("swipe") { it.swipe(from.x.px, from.y.px, to.x.px, to.y.px, ms.toInt()) }
    override fun drag(from: Pt, to: Pt, ms: Long) = run("drag") { it.drag(from.x.px, from.y.px, to.x.px, to.y.px, ms.toInt()) }
    override fun text(text: String) = run("text") { it.text(text) }
    override fun key(name: String) = run("key") { it.key(name) }
}
