package com.maxos.app.skills

import com.maxos.app.agent.ToolResult
import com.maxos.app.agent.int
import com.maxos.app.agent.str
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

class ListAppsSkill(private val live: suspend () -> AppCatalog) : Skill {
    override val tools = setOf("list_apps")

    override suspend fun prepare(tool: String, args: JsonObject, userSaid: (String) -> Boolean): Step {
        val catalog = live()
        val apps = catalog.search(args.str("query"), args.str("category")).filterNot { it.sensitive }
        val start = (args.int("offset") ?: 0).coerceIn(0, apps.size)
        val page = apps.drop(start).take(30)
        val data = buildJsonObject {
            putJsonArray("apps") {
                page.forEach { app ->
                    addJsonObject {
                        put("name", app.label)
                        put("package", app.packageName)
                        put("category", AppCatalog.categoryName(app.category))
                        val links = catalog.linksFor(app.packageName)
                        if (links.isNotEmpty()) put("screens", links.joinToString { it.opens })
                    }
                }
            }
            if (start + page.size < apps.size) put("next_offset", start + page.size)
        }
        return Step.Result(ToolResult.done("Found ${apps.size} matching apps. Private apps are omitted.", data))
    }
}
