package com.maxos.app.brains

import android.content.Context
import com.maxos.app.coworkers.OperatorBrain
import com.maxos.app.storage.TokenStore
import java.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient

/** One process's gateway wiring shared by the service and Brains settings. */
class GatewayRuntime(
    val context: Context,
    val client: OpenCodeClient,
    val tokens: TokenStore,
    val checklist: ApprovalChecklist,
    val roles: ModelRoles,
    val catalog: ModelCatalog,
    val router: GatewayRouter,
    val server: OpenCodeServer
) {
    suspend fun ensureRunning(): GatewayStatus = server.ensureRunning()
}

/** Builds the gateway runtime. Only the server password and cache touch encrypted prefs. */
fun gatewayRuntime(context: Context, http: OkHttpClient, onEvent: (String, String) -> Unit = { _, _ -> }): GatewayRuntime {
    val app = context.applicationContext
    val tokens = TokenStore(app)
    val client = OpenCodeClient(http, { tokens.openCode() })
    val prefs = app.getSharedPreferences("maxos_brains", Context.MODE_PRIVATE)
    val checklist = ApprovalChecklist(
        { key -> prefs.getString(key, null) },
        { key, value -> prefs.edit().putString(key, value).apply() }
    )
    val roles = ModelRoles(
        { key -> prefs.getString(key, null) },
        { key, value -> prefs.edit().putString(key, value).apply() }
    )
    val catalog = ModelCatalog(
        fetch = { client.models() },
        loadCache = { tokens.openCodeCache() },
        saveCache = { tokens.setOpenCodeCache(it) }
    )
    val router = GatewayRouter(
        client = client,
        checklist = checklist,
        roles = roles,
        catalog = catalog,
        onEvent = onEvent
    )
    fun ensurePassword(): String {
        tokens.openCode()?.let { return it }
        val fresh = TermuxBootstrap.randomPassword()
        tokens.setOpenCode(fresh)
        return fresh
    }
    val server = OpenCodeServer(
        client = client,
        password = { tokens.openCode() },
        ensurePassword = ::ensurePassword,
        termuxInstalled = { Termux.isInstalled(app) },
        startInTermux = { password -> Termux.startServer(app, password) },
        stopInTermux = { Termux.stopServer(app) },
        acquireWake = { Termux.wakeLock(app) }
    )
    return GatewayRuntime(app, client, tokens, checklist, roles, catalog, router, server)
}

/** Operator brain that prefers an approved gateway model and falls back to the built-in planner. */
class GatewayOperatorBrain(
    private val runtime: GatewayRuntime,
    private val fallback: OperatorBrain,
    private val role: BrainRole = BrainRole.OPERATOR
) : OperatorBrain {
    override suspend fun decide(prompt: String, screenshot: ByteArray?): String {
        val ready = withContext(Dispatchers.IO) {
            runCatching {
                val models = runtime.router.models(false)
                if (RoleRouting.pick(role, models, runtime.checklist, runtime.roles) == null) return@runCatching false
                runtime.router.health()
            }.getOrDefault(false)
        }
        if (ready) {
            val answer = runCatching {
                runtime.router.chat(role, prompt, screenshot?.let { Base64.getEncoder().encodeToString(it) })
            }.getOrNull()
            if (!answer.isNullOrBlank()) return answer
        }
        return fallback.decide(prompt, screenshot)
    }
}
