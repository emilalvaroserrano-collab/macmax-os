package com.maxos.app.agent

import com.maxos.app.BuildConfig
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.jsonObject

/** A restrictive allowlist for the connector-only evaluation APK. Shared by setup and dispatch. */
object BuildCapabilities {
    private val connectors = setOf(
        "end_session", "confirm_action", "whats_happening", "remember_note", "forget", "forget_conversation",
        "calendar", "find_contact", "set_alarm", "navigate", "notifications",
        "email_search", "email_read", "email_draft", "email_send", "email_save_attachment",
        "studio_draw", "studio_edit", "studio_look", "studio_clear", "studio_undo", "studio_scene3d",
        "studio_image", "studio_save", "studio_share", "doc_create", "doc_edit", "doc_export", "doc_open"
    )

    fun allows(tool: String, phoneControl: Boolean = BuildConfig.PHONE_CONTROL) = phoneControl || tool in connectors

    fun declarations(phoneControl: Boolean = BuildConfig.PHONE_CONTROL): JsonArray = JsonArray(
        ToolDeclarations.array.filter { allows(it.jsonObject.str("name").orEmpty(), phoneControl) }
    )
}
