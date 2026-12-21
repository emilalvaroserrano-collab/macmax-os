package com.maxos.app.access

import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess

/** Runs in Shizuku's process. Started by name; see proguard-rules.pro. */
class PowerService : IPowerInput.Stub() {
    override fun destroy() = exitProcess(0)
    override fun tap(x: Int, y: Int) = run(PowerCommands.tap(x, y))
    override fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, ms: Int) = run(PowerCommands.swipe(x1, y1, x2, y2, ms))
    override fun drag(x1: Int, y1: Int, x2: Int, y2: Int, ms: Int) = run(PowerCommands.drag(x1, y1, x2, y2, ms))
    override fun text(text: String?) = run(text?.let(PowerCommands::text))
    override fun key(name: String?) = run(name?.let(PowerCommands::key))

    private fun run(argv: List<String>?): Boolean {
        if (argv == null) return false
        val p = ProcessBuilder(argv).redirectErrorStream(true).start()
        val done = p.waitFor(8, TimeUnit.SECONDS)
        if (!done) p.destroy()
        return done && p.exitValue() == 0
    }
}
