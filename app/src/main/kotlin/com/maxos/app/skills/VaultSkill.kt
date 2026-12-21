package com.maxos.app.skills

import com.maxos.app.agent.ToolResult
import com.maxos.app.agent.toStringMap
import com.maxos.app.storage.Vault
import com.maxos.app.storage.VaultEntry
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/** Password tools. Values never appear in results, logs, ledger or conversation history. */
class VaultSkill(
    private val vault: Vault,
    private val typer: suspend (String, String) -> Boolean = { _, _ -> false },
    private val revealOnScreen: (String, String) -> Unit = { _, _ -> }
) : Skill {
    override val tools = setOf("vault_save", "vault_fill", "vault_list", "vault_show", "vault_delete")

    override suspend fun prepare(tool: String, args: JsonObject, userSaid: (String) -> Boolean): Step {
        val a = args.toStringMap()
        return when (tool) {
            "vault_save" -> {
                val label = a["label"]?.trim()?.take(60) ?: return failed("Missing label.")
                val value = a["value"]?.take(500)
                if (value.isNullOrBlank() || !userSaid(value)) {
                    return Step.Result(
                        ToolResult.blocked("Use the secure sheet to type the password, or say it yourself. I can't invent it.")
                    )
                }
                val entry = VaultEntry(label, a["username"].orEmpty().take(120), a["app_or_site"].orEmpty().take(200), value)
                Step.Ask("Save \"$label\" (${value.length} characters)?") {
                    if (vault.saveEntry(entry)) {
                        ToolResult.done("Saved \"$label\". I won't say it back.")
                    } else {
                        ToolResult.failed("Authentication was cancelled, so nothing was saved.")
                    }
                }
            }

            "vault_fill" -> {
                val label = a["label"] ?: return failed("Missing label.")
                val target = a["target"] ?: return failed("Missing target.")
                Step.Ask("Fill \"$label\" after a fingerprint?") {
                    if (vault.fill(label, target, typer)) {
                        ToolResult.done("Filled \"$label\". I didn't read the password.")
                    } else {
                        ToolResult.failed("No saved entry, or authentication was cancelled.")
                    }
                }
            }

            "vault_list" -> Step.Result(
                ToolResult.done(
                    "Saved passwords (labels only).",
                    buildJsonObject {
                        putJsonArray("labels") { vault.labels().take(50).forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) } }
                    }
                )
            )

            "vault_show" -> {
                val label = a["label"] ?: return failed("Missing label.")
                Step.Ask("Show \"$label\" on screen for 30 seconds?") {
                    val value = vault.reveal(label)
                    if (value == null) {
                        ToolResult.failed("Authentication was cancelled.")
                    } else {
                        revealOnScreen(label, value)
                        ToolResult.done("Shown on screen for 30 seconds. I won't say it or send it.")
                    }
                }
            }

            "vault_delete" -> {
                val label = a["label"] ?: return failed("Missing label.")
                Step.Ask("Delete \"$label\"?") {
                    if (vault.delete(label)) ToolResult.done("Deleted \"$label\".") else ToolResult.failed("No such entry.")
                }
            }

            else -> failed("Unknown vault tool.")
        }
    }
}
