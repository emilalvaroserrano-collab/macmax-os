package com.maxos.app.brains

import java.io.Closeable
import java.io.IOException

/** What the local OpenCode gateway is doing right now. */
enum class GatewayStatus(val message: String) {
    NOT_INSTALLED("Termux isn't installed."),
    STOPPED("The local gateway isn't running."),
    STARTING("Starting the local gateway in Termux…"),
    RUNNING("Gateway is ready."),
    AUTH_REQUIRED("The gateway refused the saved password."),
    ERROR("The gateway could not start.")
}

/**
 * Starts OpenCode in Termux on demand and waits for its health endpoint. Holds a wake lock only
 * while starting. The password is generated on this phone and passed to Termux directly,
 * never written to a URL or a log line.
 */
class OpenCodeServer(
    private val client: OpenCodeClient,
    private val password: () -> String?,
    private val ensurePassword: () -> String,
    private val termuxInstalled: () -> Boolean,
    private val startInTermux: (password: String) -> Boolean,
    private val stopInTermux: () -> Unit = {},
    private val acquireWake: () -> Closeable = { Closeable {} },
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val sleep: suspend (Long) -> Unit = { kotlinx.coroutines.delay(it) },
    private val pollMs: Long = 500,
    private val timeoutMs: Long = 20_000
) {
    suspend fun probe(): GatewayStatus = try {
        client.health()
        GatewayStatus.RUNNING
    } catch (e: OpenCodeHttpException) {
        if (e.http == 401) GatewayStatus.AUTH_REQUIRED else GatewayStatus.ERROR
    } catch (e: IOException) {
        GatewayStatus.STOPPED
    }

    suspend fun ensureRunning(): GatewayStatus {
        val first = probe()
        if (first == GatewayStatus.RUNNING) return first
        if (!termuxInstalled()) return if (first == GatewayStatus.AUTH_REQUIRED) first else GatewayStatus.NOT_INSTALLED
        val wake = acquireWake()
        try {
            val pw = password() ?: ensurePassword()
            if (!startInTermux(pw)) return GatewayStatus.ERROR
            val deadline = clock() + timeoutMs
            while (clock() < deadline) {
                sleep(pollMs)
                val now = probe()
                if (now == GatewayStatus.RUNNING || now == GatewayStatus.AUTH_REQUIRED) return now
            }
            return GatewayStatus.STOPPED
        } finally {
            wake.close()
        }
    }

    /** Best-effort stop from the Brains screen; the health check confirms. */
    suspend fun stop(): GatewayStatus {
        runCatching { stopInTermux() }
        return probe()
    }

    /** Replaces the saved password and restarts the server with it. */
    suspend fun rotatePassword(): GatewayStatus {
        ensurePassword()
        runCatching { stopInTermux() }
        sleep(pollMs)
        return ensureRunning()
    }
}
