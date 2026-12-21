package com.maxos.app.code

import android.content.Context
import com.maxos.app.storage.securePrefs
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
data class CodeFile(val path: String, val content: String)

@Serializable
data class CodeProject(
    val id: String,
    val name: String,
    val kind: String = "web",
    val files: List<CodeFile> = emptyList(),
    val updatedAt: Long = 0
)

/** Projects live encrypted on the phone. Paths are validated so nothing escapes the project. */
class CodeProjectStore(
    private val load: () -> String?,
    private val save: (String?) -> Unit,
    private val clock: () -> Long = { System.currentTimeMillis() }
) {
    private val json = Json { ignoreUnknownKeys = true }

    fun list(): List<CodeProject> = load()?.let {
        runCatching { json.decodeFromString<List<CodeProject>>(it) }.getOrNull()
    }.orEmpty()

    fun byId(id: String): CodeProject? = list().firstOrNull { it.id == id }

    fun find(ref: String): CodeProject? {
        val clean = ref.trim()
        return list().firstOrNull { it.id.equals(clean, true) } ?: list().firstOrNull { it.name.equals(clean, true) }
    }

    fun newProject(name: String, kind: String): CodeProject {
        val cleanName = sanitizeName(name.ifBlank { "project" })
        return CodeProject(id = "p" + UUID.randomUUID().toString().take(8), name = cleanName, kind = sanitizeKind(kind), updatedAt = clock())
    }

    fun save(project: CodeProject): CodeProject {
        val clean = project.copy(
            name = sanitizeName(project.name),
            kind = sanitizeKind(project.kind),
            files = project.files.filter { validPath(it.path) }
                .distinctBy { it.path }
                .take(MAX_FILES)
                .map { it.copy(path = it.path.trim(), content = it.content.take(MAX_FILE_CHARS)) },
            updatedAt = clock()
        )
        val others = list().filterNot { it.id == clean.id }
        save(json.encodeToString((others + clean).takeLast(MAX_PROJECTS)))
        return clean
    }

    fun delete(id: String): Boolean {
        val all = list()
        val next = all.filterNot { it.id == id }
        if (next.size == all.size) return false
        save(json.encodeToString(next))
        return true
    }

    companion object {
        const val MAX_PROJECTS = 30
        const val MAX_FILES = 60
        const val MAX_FILE_CHARS = 160_000
        private val SEGMENT = Regex("^[A-Za-z0-9._-]+$")
        val KINDS = setOf("web", "python", "node", "kotlin", "shell", "other")

        fun validPath(path: String): Boolean {
            val p = path.trim()
            if (p.isEmpty() || p.length > 120) return false
            if (p.startsWith("/") || p.contains('\\') || p.any { it.code < 32 }) return false
            val parts = p.split('/')
            if (parts.any { it.isEmpty() || it == "." || it == ".." }) return false
            return parts.all { SEGMENT.matches(it) }
        }

        fun sanitizeName(name: String): String = name.trim().replace(Regex("[^A-Za-z0-9 ._-]"), "").trim('.').take(60).ifBlank { "project" }

        fun sanitizeKind(kind: String): String = kind.trim().lowercase().takeIf { it in KINDS } ?: "other"

        fun open(context: Context): CodeProjectStore {
            val prefs = securePrefs(context.applicationContext, "maxos_code")
            return CodeProjectStore(
                load = { prefs.getString(KEY, null) },
                save = { json -> prefs.edit().putString(KEY, json).apply() }
            )
        }

        private const val KEY = "projects"
    }
}
