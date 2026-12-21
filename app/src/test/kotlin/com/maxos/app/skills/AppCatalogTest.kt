package com.maxos.app.skills

import com.maxos.app.agent.ToolStatus
import java.io.File
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppCatalogTest {
    private val video = AppEntry("YouTube", "com.google.android.youtube", 1, category = 2)
    private val links = Json.decodeFromString<List<DeepLink>>(File("src/main/res/raw/deep_links.json").readText())
    private var installed = listOf(video)

    @Test fun refreshRejectsDisabledPackagesAndDetectsReplacement() {
        var sequence = 0L
        val removed = mutableListOf<AppEntry>()
        val apps = AppCatalog(
            { installed },
            links,
            readSequence = { sequence },
            changedSince = { PackageChanges(it + 1, listOf(video.packageName)) },
            saveSequence = { sequence = it },
            onRemoved = { removed += it }
        )
        assertEquals(installed, apps.catchUp().added)
        assertEquals(installed, apps.find("youtub"))
        assertEquals(installed, apps.find(video.packageName))
        assertEquals(installed, apps.search(null, "video"))
        assertEquals("Game", AppCatalog.categoryName(0))
        assertEquals("Other", AppCatalog.categoryName(-1))
        installed = listOf(video.copy(versionCode = 2))
        assertEquals(installed, apps.catchUp().updated)
        assertEquals(2L, sequence)
        installed = listOf(video.copy(launchable = false))
        apps.catchUp()
        assertEquals(2L, removed.single().versionCode)
        assertTrue(apps.linksFor(video.packageName).isEmpty())
        assertTrue(apps.find("YouTube").isEmpty())
    }

    @Test fun curatedLinksNeverAcceptAnArbitraryDestination() {
        val apps = AppCatalog({ installed }, links)
        apps.refresh()
        val pkg = video.packageName
        assertNull(apps.deepLink(pkg))
        assertNull(apps.deepLink(pkg, "https://example.org"))
        assertNull(apps.deepLink(pkg, "search"))
        assertEquals("https://www.youtube.com/results?search_query=a%26b%20%23%2F%C3%B1", apps.deepLink(pkg, query = "a&b #/ñ")!!.expand("a&b #/ñ"))
        assertTrue(links.all { !it.reachesOthers && "{text}" !in it.template })
    }

    @Test fun listIsLiveAndOmitsPrivateApps() = runTest {
        val apps = AppCatalog({ installed }, links)
        val skill = ListAppsSkill { apps.also { it.refresh() } }
        suspend fun list() = (skill.prepare("list_apps", buildJsonObject {}) { false } as Step.Result).result.data.toString()
        assertTrue(list().contains("YouTube"))
        installed = listOf(AppEntry("Secret", "bank.test", sensitive = true))
        assertFalse(list().contains("Secret"))
        assertFalse(list().contains("YouTube"))
    }

    @Test fun savedRoutineCannotSilentlyUseAnAppWithTheSameLabel() = runTest {
        val disk = mutableMapOf<String, String?>()
        val apps = AppCatalog({ installed })
        val skill = RoutineSkill(RoutineStore(disk::get, disk::set), { apps.also { it.refresh() } }) { true }
        suspend fun call(action: String) = (
            skill.prepare(
                "routine",
                buildJsonObject {
                    put("action", action)
                    put("name", "Video")
                    put("steps", Json.parseToJsonElement("""["Open YouTube"]"""))
                }
            ) { true } as Step.Result
            ).result
        assertEquals(ToolStatus.DONE, call("save").status)
        installed = listOf(video.copy(packageName = "other"))
        assertEquals(ToolStatus.FAILED, call("run").status)
        installed = listOf(video)
        assertEquals(ToolStatus.DONE, call("run").status)
    }
}
