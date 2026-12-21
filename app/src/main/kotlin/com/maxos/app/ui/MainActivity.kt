package com.maxos.app.ui

import android.Manifest
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.window.SplashScreenView
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.RequiresApi
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.maxos.app.access.MaxOsAccessibilityService
import com.maxos.app.core.AgentStateHolder
import com.maxos.app.service.MaxOsForegroundService
import com.maxos.app.storage.AgentSettings
import com.maxos.app.storage.ConversationStore
import com.maxos.app.storage.MemoryStore
import com.maxos.app.storage.SecureApiKeyStore
import com.maxos.app.storage.UsageStore
import com.maxos.app.voice.Voice
import com.maxos.app.voice.VoiceStore
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val bars = SystemBarStyle.dark(Color.TRANSPARENT)
        enableEdgeToEdge(bars, bars)
        if (Build.VERSION.SDK_INT >= 31) splashScreen.setOnExitAnimationListener(::shrinkIntoOrb)
        com.maxos.app.connectors.OAuthRouter.handle(intent?.dataString)
        val keys = SecureApiKeyStore(this)
        setContent {
            MaxTheme {
                Surface(Modifier.fillMaxSize()) { Box(Modifier.systemBarsPadding().imePadding()) { Root(keys) } }
            }
        }
    }

    @Composable
    private fun Root(keys: SecureApiKeyStore) {
        var hasKey by remember { mutableStateOf(keys.get() != null) }
        var hasMic by remember { mutableStateOf(granted(Manifest.permission.RECORD_AUDIO)) }
        var hasNotif by remember { mutableStateOf(notificationsGranted()) }
        val state by AgentStateHolder.state.collectAsStateWithLifecycle()

        val phone by MaxOsAccessibilityService.instance.collectAsStateWithLifecycle()
        val usage = remember { UsageStore(this) }

        val settings = remember { AgentSettings(this) }
        var page by rememberSaveable { mutableStateOf(Page.HOME) }
        val settingsScroll = rememberScrollState()
        val voices = remember { VoiceStore(this) }
        val voice by voices.current.collectAsStateWithLifecycle(remember { voices.currentNow() })
        val picked by voices.selected.collectAsStateWithLifecycle(remember { voices.selectedNow() })
        val pickVoice: (Voice) -> Unit = { lifecycleScope.launch { voices.select(it) } }
        var thinking by remember { mutableStateOf(settings.thinkingStyle) }
        var onboarded by remember { mutableStateOf(settings.onboarded) }
        var disclosed by rememberSaveable { mutableStateOf(false) }
        // The volume buttons follow whatever is audible: the call-style session, or voice samples.
        LaunchedEffect(state.active, state.textOnly) { volumeControlStream = if (state.active && !state.textOnly) AudioManager.STREAM_VOICE_CALL else AudioManager.STREAM_MUSIC }
        var controlMode by remember { mutableStateOf(settings.controlMode) }
        var powerInputOn by remember { mutableStateOf(settings.powerInput) }
        var diagLowThinking by remember { mutableStateOf(settings.diagLowThinking) }
        val memory = remember { MemoryStore.open(this) }
        var wakeWordOn by remember { mutableStateOf(settings.wakeWord) }
        val setWakeWord = { on: Boolean ->
            settings.wakeWord = on
            wakeWordOn = on
            MaxOsForegroundService.applyWakeSetting(this)
        }
        var voiceGain by remember { mutableStateOf(settings.voiceGain) }
        var actionTrailOn by remember { mutableStateOf(settings.actionTrail) }
        var autoClearDays by remember { mutableStateOf(settings.autoClearDays) }
        var browserUrl by remember { mutableStateOf<String?>(null) }
        var studioOpen by remember { mutableStateOf(false) }
        var codeOpen by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) {
            browserUrl = takeBrowser()
            studioOpen = takeStudio()
            if (takeCode()) codeOpen = true
            browserRequests.collect { url ->
                pendingBrowser = null
                browserUrl = url
            }
        }
        LaunchedEffect(Unit) {
            codeRequests.collect {
                if (takeCode()) codeOpen = true
            }
        }
        LaunchedEffect(Unit) {
            studioRequests.collect {
                if (takeStudio()) studioOpen = true
            }
        }

        // The user comes back here from system settings, so look again each time.
        LifecycleResumeEffect(phone) {
            val activePhone = phone
            activePhone?.setAppVisible(true)
            hasMic = granted(Manifest.permission.RECORD_AUDIO)
            hasNotif = notificationsGranted()
            wakeWordOn = settings.wakeWord // the notification can turn it off
            if (wakeWordOn && hasMic && hasKey) MaxOsForegroundService.applyWakeSetting(this@MainActivity)
            onPauseOrDispose { activePhone?.setAppVisible(false) }
        }

        var pendingVoice by remember { mutableStateOf(false) }
        fun startVoice() {
            if (state.textOnly) MaxOsForegroundService.voice(this) else MaxOsForegroundService.start(this)
        }
        val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
            hasMic = granted(Manifest.permission.RECORD_AUDIO)
            hasNotif = notificationsGranted()
            if (pendingVoice && hasMic) startVoice()
            pendingVoice = false
            // After two refusals Android stops asking; App info is then the only way.
            if (result.any { (name, ok) -> !ok && !shouldShowRequestPermissionRationale(name) }) openAppInfo()
        }
        val requestPermissions = {
            val wanted = buildList {
                if (!hasMic) add(Manifest.permission.RECORD_AUDIO)
                if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
            }
            launcher.launch(wanted.toTypedArray())
        }

        val voiceRequest: () -> Unit = {
            if (granted(Manifest.permission.RECORD_AUDIO)) {
                startVoice()
            } else {
                pendingVoice = true
                launcher.launch(arrayOf(Manifest.permission.RECORD_AUDIO))
            }
        }

        val settingsPage = @Composable {
            BackHandler { page = Page.HOME }
            SettingsScreen(
                scroll = settingsScroll,
                instructions = memory.instructions,
                onInstructions = memory::saveInstructions,
                actionDelay = settings.actionDelayMs,
                onActionDelay = { settings.actionDelayMs = it },
                voice = picked,
                sessionActive = state.active,
                onVoiceChange = pickVoice,
                thinkingStyle = thinking,
                onThinkingStyleChange = {
                    settings.thinkingStyle = it
                    thinking = it
                },
                hasKey = hasKey,
                onOpenNotes = { page = Page.NOTES },
                onOpenAbout = { page = Page.ABOUT },
                onOpenDiagnostics = { page = Page.DIAGNOSTICS },
                controlMode = controlMode,
                onControlModeChange = {
                    settings.controlMode = it
                    controlMode = it
                    if (state.active) MaxOsForegroundService.controlModeChanged(this)
                },
                wakeWordOn = wakeWordOn,
                onWakeWordChange = setWakeWord,
                noteCount = memory.facts.size,
                voiceGain = voiceGain,
                onVoiceGainChange = {
                    settings.voiceGain = it
                    voiceGain = it
                },
                hasMic = hasMic,
                hasNotifications = hasNotif,
                phoneControlOn = phone != null,
                onRequestPermissions = requestPermissions,
                onOpenAppSettings = ::openAppInfo,
                onOpenAccessibilitySettings = { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) },
                onOpenUsage = { page = Page.USAGE },
                onBack = { page = Page.HOME },
                powerInputOn = powerInputOn,
                onPowerInputChange = { on ->
                    settings.powerInput = on
                    powerInputOn = on
                },
                diagLowThinkingOn = diagLowThinking,
                onDiagLowThinkingChange = { on ->
                    settings.diagLowThinking = on
                    diagLowThinking = on
                },
                actionTrailOn = actionTrailOn,
                onActionTrailChange = {
                    settings.actionTrail = it
                    phone?.setActionTrail(it)
                    actionTrailOn = it
                },
                autoClearDays = autoClearDays,
                onAutoClearDaysChange = {
                    settings.autoClearDays = it
                    autoClearDays = it
                },
                onClearConversation = {
                    if (state.active) MaxOsForegroundService.stop(this)
                    ConversationStore.open(this).clear()
                },
                onOpenBrowser = { browserUrl = "https://duckduckgo.com" },
                onOpenStudio = { studioOpen = true },
                onOpenVault = { page = Page.VAULT },
                onOpenBrains = { page = Page.BRAINS },
                onOpenObserver = { page = Page.OBSERVER },
                onShutdown = {
                    setWakeWord(false)
                    if (state.active) MaxOsForegroundService.stop(this)
                    if (com.maxos.app.BuildConfig.PHONE_CONTROL) startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                    finishAffinity()
                }
            )
        }

        if (page == Page.VAULT) {
            BackHandler { page = Page.SETTINGS }
            VaultScreen { page = Page.SETTINGS }
        } else if (page == Page.BRAINS) {
            BackHandler { page = Page.SETTINGS }
            BrainsScreen { page = Page.SETTINGS }
        } else if (page == Page.OBSERVER) {
            BackHandler { page = Page.SETTINGS }
            ObserverScreen { page = Page.SETTINGS }
        } else if (codeOpen) {
            BackHandler { codeOpen = false }
            CodeScreen { codeOpen = false }
        } else if (studioOpen) {
            BackHandler { studioOpen = false }
            StudioScreen { studioOpen = false }
        } else if (browserUrl != null) {
            BackHandler { browserUrl = null }
            BrowserScreen(browserUrl!!) { browserUrl = null }
        } else if (state.camera) {
            val close: () -> Unit = { MaxOsForegroundService.feed(this, "off") }
            BackHandler { close() }
            CameraScreen(voice.displayName, state.captions.joinToString(" "), close)
        } else if (!onboarded) {
            if (!disclosed) {
                DisclosureScreen { disclosed = true }
            } else {
                BackHandler { disclosed = false }
                PickVoiceScreen(picked, state.active, pickVoice) {
                    settings.onboarded = true
                    onboarded = true
                }
            }
        } else if (page == Page.USAGE) {
            BackHandler { page = Page.SETTINGS }
            UsageScreen(
                today = usage.today(),
                month = usage.month(),
                onRemoveKey = {
                    MaxOsForegroundService.stop(this)
                    keys.clear()
                    hasKey = false
                    page = Page.HOME
                },
                onBack = { page = Page.SETTINGS }
            )
        } else if (page == Page.NOTES) {
            BackHandler { page = Page.SETTINGS }
            NotesScreen(memory) { page = Page.SETTINGS }
        } else if (page == Page.DIAGNOSTICS) {
            BackHandler { page = Page.SETTINGS }
            DiagnosticsScreen { page = Page.SETTINGS }
        } else if (page == Page.ABOUT) {
            BackHandler { page = Page.SETTINGS }
            AboutScreen({ page = Page.LEGAL }) { page = Page.SETTINGS }
        } else if (page == Page.LEGAL) {
            BackHandler { page = Page.ABOUT }
            LegalScreen { page = Page.ABOUT }
        } else if (page == Page.SETTINGS) {
            settingsPage()
        } else if (!hasKey) {
            SetupScreen(
                hasKey = hasKey,
                hasMic = hasMic,
                hasNotifications = hasNotif,
                onSaveKey = {
                    keys.set(it)
                    hasKey = true
                },
                onRequestPermissions = requestPermissions,
                onOpenSettings = { page = Page.SETTINGS }
            )
        } else {
            OrbScreen(
                name = voice.displayName,
                state = state,
                onOrbTap = {
                    if (state.active) {
                        MaxOsForegroundService.stop(this)
                    } else {
                        AgentStateHolder.reset()
                        voiceRequest()
                    }
                },
                onMessage = { MaxOsForegroundService.message(this, it) },
                onVoice = voiceRequest,
                onTextOnly = { MaxOsForegroundService.textOnly(this) },
                onTakeOver = {
                    if (state.takenOver) MaxOsForegroundService.resume(this) else MaxOsForegroundService.takeOver(this)
                },
                onScreen = { MaxOsForegroundService.feed(this, if (state.screenShare) "off" else "screen") },
                onToggleMute = { MaxOsForegroundService.toggleMute(this) },
                onCamera = { MaxOsForegroundService.feed(this, "camera") },
                onAnswer = { id, approved -> MaxOsForegroundService.answer(this, id, approved) },
                phoneControlOn = phone != null,
                wakeWordOn = wakeWordOn,
                onWakeWordOn = { if (hasMic) setWakeWord(true) else requestPermissions() },
                onOpenSettings = { page = Page.SETTINGS },
                onChangeKey = {
                    AgentStateHolder.reset()
                    keys.clear()
                    hasKey = false
                }
            )
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        com.maxos.app.connectors.OAuthRouter.handle(intent.dataString)
        codeRequests.tryEmit(Unit)
    }

    /** The splash orb shrinks into the one on Home, unless animations are off. */
    @RequiresApi(31)
    private fun shrinkIntoOrb(splash: SplashScreenView) {
        val icon = splash.iconView
        if (icon == null || !ValueAnimator.areAnimatorsEnabled()) return splash.remove()
        val at = IntArray(2).also(icon::getLocationInWindow)
        val target = HomeOrb.center
        icon.animate().setDuration(300).scaleX(0f).scaleY(0f)
            .translationXBy(target?.let { it.x - at[0] - icon.width / 2f } ?: 0f)
            .translationYBy(target?.let { it.y - at[1] - icon.height / 2f } ?: 0f)
            .withEndAction(splash::remove)
        splash.background?.mutate()?.let { ObjectAnimator.ofInt(it, "alpha", 255, 0).setDuration(300).start() }
    }

    private fun openAppInfo() = startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))

    companion object {
        /** Voice can open the browser even when MainActivity is not in front. */
        @Volatile private var pendingBrowser: String? = null
        private val browserRequests = kotlinx.coroutines.flow.MutableSharedFlow<String>(extraBufferCapacity = 8)

        fun openBrowser(context: android.content.Context, url: String) {
            pendingBrowser = url
            browserRequests.tryEmit(url)
            context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        }
        fun takeBrowser(): String? = pendingBrowser.also { pendingBrowser = null }

        @Volatile private var openStudio = false
        private val studioRequests = kotlinx.coroutines.flow.MutableSharedFlow<Unit>(extraBufferCapacity = 8)

        /** Opens Max Studio, bringing the app forward even when a session runs behind it. */
        fun showStudio(context: android.content.Context) {
            openStudio = true
            studioRequests.tryEmit(Unit)
            context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        }
        fun takeStudio(): Boolean = openStudio.also { openStudio = false }

        @Volatile private var pendingCode = false
        private val codeRequests = kotlinx.coroutines.flow.MutableSharedFlow<Unit>(extraBufferCapacity = 8)

        /** Opens the code view, bringing the app forward even when a session runs behind it. */
        fun showCode(context: android.content.Context) {
            pendingCode = true
            codeRequests.tryEmit(Unit)
            context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        }
        fun takeCode(): Boolean = pendingCode.also { pendingCode = false }
    }

    private fun granted(p: String) = ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED
    private fun notificationsGranted() = Build.VERSION.SDK_INT < 33 || granted(Manifest.permission.POST_NOTIFICATIONS)
}

private enum class Page { HOME, SETTINGS, USAGE, NOTES, ABOUT, LEGAL, DIAGNOSTICS, STUDIO, VAULT, BRAINS, OBSERVER }
