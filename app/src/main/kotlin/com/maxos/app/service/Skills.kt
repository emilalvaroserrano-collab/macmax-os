package com.maxos.app.service

import android.content.Context
import com.maxos.app.access.InstalledApps
import com.maxos.app.access.MaxOsAccessibilityService
import com.maxos.app.browser.BrowserHolder
import com.maxos.app.browser.BrowserSkill
import com.maxos.app.browser.browserStores
import com.maxos.app.browser.openSecureTab
import com.maxos.app.code.AndroidTermuxRunner
import com.maxos.app.code.CodeExports
import com.maxos.app.code.CodeProjectStore
import com.maxos.app.code.CodeRunner
import com.maxos.app.code.CodeSkill
import com.maxos.app.connectors.AttachmentStore
import com.maxos.app.connectors.DriveClient
import com.maxos.app.connectors.GmailClient
import com.maxos.app.connectors.GoogleAuth
import com.maxos.app.core.ActivityBridge
import com.maxos.app.core.ActivityTracker
import com.maxos.app.skills.AndroidPhoneApps
import com.maxos.app.skills.DirectSkill
import com.maxos.app.skills.GameSkill
import com.maxos.app.skills.GmailSkill
import com.maxos.app.skills.ListAppsSkill
import com.maxos.app.skills.MaxNotificationListener
import com.maxos.app.skills.NotificationSkill
import com.maxos.app.skills.ReminderSkill
import com.maxos.app.skills.RoutineSkill
import com.maxos.app.skills.Skill
import com.maxos.app.skills.VaultSkill
import com.maxos.app.storage.AgentSettings
import com.maxos.app.storage.SecureApiKeyStore
import com.maxos.app.storage.SheetAuthGate
import com.maxos.app.storage.SpendingCap
import com.maxos.app.storage.TokenStore
import com.maxos.app.storage.Vault
import com.maxos.app.storage.reminderStore
import com.maxos.app.storage.routineStore
import com.maxos.app.studio.AndroidStudioPlatform
import com.maxos.app.studio.GeminiImageMaker
import com.maxos.app.studio.StudioBudget
import com.maxos.app.studio.StudioDrive
import com.maxos.app.studio.StudioExport
import com.maxos.app.studio.StudioFiles
import com.maxos.app.studio.StudioHost
import com.maxos.app.studio.StudioSkill
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient

/** Everything Max can do without the screen, backed by the real phone. */
fun phoneSkills(
    context: Context,
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    coding: suspend (String) -> String = { throw IllegalStateException("Code tasks need the local gateway. Open Brains settings first.") },
    update: (String) -> Unit = {},
    activity: ActivityTracker? = ActivityBridge.tracker,
    sendImage: ((ByteArray) -> Unit)? = null,
    cap: SpendingCap? = null
): List<Skill> {
    val tokens = TokenStore(context)
    val http = OkHttpClient()
    val vault = Vault.open(context, SheetAuthGate())
    val browser = browserStores(context)
    val auth = GoogleAuth(http, tokens, { AgentSettings(context).oauthClientId.takeIf { it.isNotBlank() } })
    val outbox = AttachmentStore(context)
    val codeStore = CodeProjectStore.open(context)
    val codeRunner = CodeRunner(
        store = codeStore,
        brain = coding,
        sandboxFor = { kind -> com.maxos.app.code.sandboxFor(kind, AndroidTermuxRunner(context)) },
        scope = scope,
        activity = activity,
        notify = update
    )
    val gmail = GmailClient(
        http,
        { auth.accessToken() },
        refresh = { auth.forceRefresh() }
    )
    val mail = GmailSkill(gmail, attachmentSource = { name -> outbox.resolve(name) }, saveAttachment = { name, bytes -> saveToDownloads(context, name, bytes) })
    return listOf(
        DirectSkill(AndroidPhoneApps(context), mail),
        BrowserSkill(
            current = BrowserHolder::current,
            open = { url, google ->
                if (google) {
                    if (!openSecureTab(context, url)) com.maxos.app.ui.MainActivity.openBrowser(context, url)
                } else {
                    com.maxos.app.ui.MainActivity.openBrowser(context, url)
                }
            },
            guard = com.maxos.app.agent.SafetyGuard.fromJson(context.resources.openRawResource(com.maxos.app.R.raw.safety_rules).bufferedReader().use { it.readText() }),
            domains = context.resources.openRawResource(com.maxos.app.R.raw.sensitive_domains).bufferedReader().use { Json.decodeFromString(it.readText()) },
            activity = ActivityBridge.tracker,
            sitePrefs = browser.sitePrefs,
            history = browser.history
        ),
        ListAppsSkill(InstalledApps.get(context)::live),
        RoutineSkill(routineStore(context), InstalledApps.get(context)::live) { MaxOsAccessibilityService.instance.value != null },
        NotificationSkill(MaxNotificationListener.inbox),
        mail,
        VaultSkill(vault),
        studioSkill(context, http, auth, sendImage, cap),
        CodeSkill(
            runner = codeRunner,
            store = codeStore,
            termuxRunner = AndroidTermuxRunner(context),
            export = { project -> CodeExports.save(context, project) },
            share = { project -> CodeExports.share(context, project) },
            openScreen = { com.maxos.app.ui.MainActivity.showCode(context) }
        ),
        GameSkill(),
        ReminderSkill(reminderStore(context), AndroidReminderClock(context))
    )
}

private suspend fun saveToDownloads(context: Context, name: String, bytes: ByteArray): String? = withContext(Dispatchers.IO) {
    runCatching {
        val base = context.getExternalFilesDir(android.os.Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir
        val dir = File(base, "Email").apply { mkdirs() }
        val file = File(dir, name)
        file.writeBytes(bytes)
        file.absolutePath
    }.getOrNull()
}

/** Studio with its renderer, image maker (same service key as the voice), Drive and the spending cap. */
private fun studioSkill(context: Context, http: OkHttpClient, auth: GoogleAuth, sendImage: ((ByteArray) -> Unit)?, cap: SpendingCap?): StudioSkill {
    val (session, assets, library) = StudioHost.start(context.applicationContext.filesDir)
    val drive = DriveClient(http, { auth.accessToken() }, refresh = { auth.forceRefresh() })
    val budget = cap?.let { c ->
        object : StudioBudget {
            override fun allowed() = c.state() != "stop"
            override fun spend(php: Float) = c.add(php)
        }
    }
    return StudioSkill(
        session = session,
        library = library,
        assets = assets,
        export = StudioExport(assets::get, StudioFiles::toJpeg),
        platform = AndroidStudioPlatform(context.applicationContext),
        images = GeminiImageMaker(http, { SecureApiKeyStore(context).get() }),
        budget = budget,
        drive = StudioDrive { file, googleType -> drive.upload(file.name, file.bytes, file.mime, googleType).link },
        sendImage = sendImage
    )
}
