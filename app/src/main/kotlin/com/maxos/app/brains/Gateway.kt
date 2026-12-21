package com.maxos.app.brains

import java.io.IOException
import java.util.Base64
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Failures meant for the user (missing approval, wrong password, quota cooling). */
class GatewayException(message: String, val code: String = "gateway") : IOException(message)

/** Approved/cached model catalog fetched from the local gateway. Pricing is cached encrypted by the store. */
class ModelCatalog(
    private val fetch: suspend () -> List<ModelInfo>,
    private val loadCache: () -> String?,
    private val saveCache: (String?) -> Unit
) {
    private val json = Json { ignoreUnknownKeys = true }

    fun cached(): List<ModelInfo> = loadCache()?.let {
        runCatching { json.decodeFromString<List<ModelInfo>>(it) }.getOrNull()
    }.orEmpty()

    suspend fun refresh(): List<ModelInfo> {
        val fresh = fetch()
        saveCache(json.encodeToString(fresh))
        return fresh
    }

    suspend fun models(force: Boolean = false): List<ModelInfo> = when {
        force -> runCatching { refresh() }.getOrElse { cached() }
        cached().isNotEmpty() -> cached()
        else -> runCatching { refresh() }.getOrElse { emptyList() }
    }
}

/**
 * Routes a non-voice role to an approved model through OpenCode's local server.
 * Rotates models (never accounts) on quota errors, caps switches at [maxSwitches], and emits
 * events for the ledger. Paid models run only when the user ticked them in Settings.
 */
class GatewayRouter(
    private val client: OpenCodeClient,
    private val checklist: ApprovalChecklist,
    private val roles: ModelRoles,
    private val catalog: ModelCatalog,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val cooldownMs: Long = 15 * 60_000L,
    private val maxSwitches: Int = 5,
    private val onEvent: (String, String) -> Unit = { _, _ -> }
) {
    private var currentModels: List<ModelInfo> = emptyList()
    private val rotator = ModelRotator({ currentModels }, clock, cooldownMs, maxSwitches)

    suspend fun health(): Boolean = runCatching {
        client.health()
        true
    }.getOrDefault(false)

    suspend fun models(force: Boolean = false): List<ModelInfo> {
        val list = catalog.models(force)
        currentModels = list
        return list
    }

    /** Approved models only, in the order the gateway listed them. */
    fun approved(models: List<ModelInfo> = currentModels): List<ModelInfo> = models.filter { checklist.isApproved(it) }

    suspend fun chat(
        role: BrainRole,
        prompt: String,
        imageBase64: String? = null,
        modelOverride: String? = null
    ): String {
        val all = models(false)
        if (all.isEmpty()) {
            fail("No models are available yet. Open Brains in Settings and check the local gateway.", "no_models")
        }
        val chosen = if (modelOverride != null) {
            all.firstOrNull { it.id == modelOverride && checklist.isApproved(it) }
                ?: fail("That model isn't approved. Only Settings can approve paid models.", "not_approved")
        } else {
            RoleRouting.pick(role, all, checklist, roles)
                ?: fail("No approved model is available for ${role.label}. Tick one in Brains settings.", "no_model")
        }
        rotator.resetSwitches()
        var current = chosen
        var last: OpenCodeHttpException? = null
        while (true) {
            onEvent("model_used", "${role.key}:${current.id}")
            try {
                return if (role == BrainRole.CODING && imageBase64 == null) {
                    client.code(prompt, current.id).second.ifBlank { "The coding model returned no text." }
                } else {
                    client.relay(prompt, current.id, imageBase64 = imageBase64)
                }
            } catch (e: OpenCodeHttpException) {
                if (e.http == 401) fail("OpenCode refused the server password. Start the gateway again from Brains settings.", "auth")
                if (!rotator.isQuotaError(e.http, e.body)) {
                    fail(e.message ?: "OpenCode returned HTTP ${e.http}.", "http_${e.http}")
                }
                last = e
                onEvent("quota", "${role.key}:${current.id}:${e.http}")
                if (!rotator.canSwitch()) break
                val next = rotator.nextAfter(current.id) { checklist.isApproved(it) } ?: break
                rotator.noteSwitch()
                onEvent("switch", "${role.key}:${current.id}->${next.id}")
                current = next
            } catch (e: IOException) {
                fail(e.message ?: "OpenCode is not reachable. Start it in termux first.", "unreachable")
            }
        }
        fail(
            if (last != null) "Every approved model hit its quota limit. Try again later or approve another model." else "No other approved model is ready.",
            "cooling"
        )
    }

    private fun fail(message: String, code: String): Nothing = throw GatewayException(message, code)

    /** Last routing state for Connections/Brains diagnostics. */
    fun diagnostics(): String {
        val cooling = rotator.cooldowns()
        return "approved ${approved().size}/${currentModels.size}" + if (cooling.isNotEmpty()) " · cooling ${cooling.size}" else ""
    }
}

/** Exposes one gateway-routed role as a [ModelProvider]. */
class OpenCodeProvider(
    private val router: GatewayRouter,
    override val id: String,
    private val role: BrainRole,
    override val capabilities: Capabilities = Capabilities(
        tools = role != BrainRole.RELAY,
        vision = role == BrainRole.VISION,
        json = true
    )
) : ModelProvider {
    override suspend fun chat(prompt: String, image: ByteArray?, model: String?): String = router.chat(role, prompt, image?.let { Base64.getEncoder().encodeToString(it) }, model)

    override suspend fun health(): Boolean = router.health()
}
