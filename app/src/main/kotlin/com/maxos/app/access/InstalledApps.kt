package com.maxos.app.access

import android.content.Context
import android.content.Intent
import android.content.pm.LauncherApps
import android.os.Build
import android.os.Process
import android.os.UserHandle
import com.maxos.app.R
import com.maxos.app.core.ActivityBridge
import com.maxos.app.skills.AppCatalog
import com.maxos.app.skills.AppEntry
import com.maxos.app.skills.DeepLink
import com.maxos.app.skills.PackageChanges
import com.maxos.app.storage.AppMapStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json

/** Only the current profile's launcher activities. No broad package visibility permission. */
class InstalledApps private constructor(private val context: Context) {
    private val pm = context.packageManager
    private val launcher = context.getSystemService(LauncherApps::class.java)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val prefs = context.getSharedPreferences("app_changes", Context.MODE_PRIVATE)
    val maps by lazy { AppMapStore.open(context) }
    private val catalog by lazy {
        val links = context.resources.openRawResource(R.raw.deep_links).bufferedReader().use { Json.decodeFromString<List<DeepLink>>(it.readText()) }
        AppCatalog(
            installedNow = ::query,
            deepLinks = links,
            readSequence = { prefs.getLong("sequence", 0) },
            changedSince = { seq -> pm.getChangedPackages(seq.toInt())?.let { PackageChanges(it.sequenceNumber.toLong(), it.packageNames) } },
            saveSequence = { prefs.edit().putLong("sequence", it).apply() },
            onRemoved = { maps.forget(it.packageName) },
            onUpdated = { maps.forget(it.packageName) }
        )
    }

    private val callback = object : LauncherApps.Callback() {
        override fun onPackageAdded(packageName: String, user: UserHandle) = changed(user)
        override fun onPackageRemoved(packageName: String, user: UserHandle) = changed(user)
        override fun onPackageChanged(packageName: String, user: UserHandle) = changed(user)
        override fun onPackagesAvailable(packageNames: Array<String>, user: UserHandle, replacing: Boolean) = changed(user)
        override fun onPackagesUnavailable(packageNames: Array<String>, user: UserHandle, replacing: Boolean) = changed(user)

        private fun changed(user: UserHandle) {
            if (user == Process.myUserHandle()) scope.launch { refresh() }
        }
    }

    init {
        launcher.registerCallback(callback)
        scope.launch { refresh() }
    }

    private fun query(): List<AppEntry> {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return pm.queryIntentActivities(intent, 0).distinctBy { it.activityInfo.packageName }.mapNotNull { resolved ->
            val info = resolved.activityInfo
            val pkg = info.packageName
            if (!info.enabled || !info.exported || !info.applicationInfo.enabled || pkg == context.packageName) return@mapNotNull null
            val details = runCatching { pm.getPackageInfo(pkg, 0) }.getOrNull() ?: return@mapNotNull null

            @Suppress("DEPRECATION")
            val version = if (Build.VERSION.SDK_INT >= 28) details.longVersionCode else details.versionCode.toLong()
            val label = resolved.loadLabel(pm).toString().replace(Regex("[\\p{C}\\s]+"), " ").trim().take(64)
            AppEntry(label, pkg, version, info.applicationInfo.category, SensitiveApps.isSensitive(pkg))
        }
    }

    private var initialized = false

    @Synchronized
    private fun refresh(): AppCatalog {
        val change = catalog.catchUp()
        if (!initialized) {
            maps.known().forEach { m ->
                if (catalog.byPackage(m.packageName)?.versionCode != m.versionCode) maps.forget(m.packageName)
            }
            initialized = true
        } else if ((change.added + change.removed + change.updated).none { it.sensitive }) {
            change.message()?.let { ActivityBridge.tracker?.news(it) }
        }
        return catalog
    }

    suspend fun live(): AppCatalog = withContext(Dispatchers.IO) { refresh() }

    fun version(pkg: String): Long? = catalog.byPackage(pkg)?.versionCode

    companion object {
        private var instance: InstalledApps? = null

        @Synchronized
        fun get(context: Context): InstalledApps = instance ?: InstalledApps(context.applicationContext).also { instance = it }
    }
}
