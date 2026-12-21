package com.maxos.app.brains

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import androidx.core.content.ContextCompat
import com.maxos.app.BuildConfig
import java.io.Closeable
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/** Pure helpers for the Termux gateway bootstrap, kept JVM-testable. */
object TermuxBootstrap {
    const val TERMUX_PACKAGE = "com.termux"
    const val RUN_COMMAND_ACTION = "com.termux.RUN_COMMAND"
    const val TERMUX_PERMISSION = "com.termux.permission.RUN_COMMAND"
    const val RUN_COMMAND_PATH = "com.termux.RUN_COMMAND_PATH"
    const val RUN_COMMAND_ARGUMENTS = "com.termux.RUN_COMMAND_ARGUMENTS"
    const val RUN_COMMAND_WORKDIR = "com.termux.RUN_COMMAND_WORKDIR"
    const val RUN_COMMAND_BACKGROUND = "com.termux.RUN_COMMAND_BACKGROUND"
    const val RUN_COMMAND_SESSION_ACTION = "com.termux.RUN_COMMAND_SESSION_ACTION"
    const val BASH_PATH = "/data/data/com.termux/files/usr/bin/bash"
    const val HOME_PATH = "/data/data/com.termux/files/home"
    const val ASSET = "termux/opencode-bootstrap.sh"

    fun sha256Hex(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    /** Only an APK that matches the pinned checksum may be installed. */
    fun verifyApk(bytes: ByteArray, expectedSha256: String): Boolean {
        val expected = expectedSha256.trim().lowercase()
        if (!Regex("^[0-9a-f]{64}$").matches(expected)) return false
        if (bytes.isEmpty()) return false
        val actual = sha256Hex(bytes)
        return MessageDigest.isEqual(actual.toByteArray(), expected.toByteArray())
    }

    /** The shell command handed to Termux: exports the saved password for this process only. */
    fun command(script: String, password: String): String = "export OPENCODE_SERVER_PASSWORD=" + shellQuote(password) + "\n" + script

    /** Builds a Termux RUN_COMMAND intent that starts the local server with the saved password. */
    fun runCommandIntent(script: String, password: String, background: Boolean = true, packageName: String = TERMUX_PACKAGE): Intent = scriptIntent(command(script, password), background, packageName)

    /** Builds a Termux RUN_COMMAND intent for a fixed script with no extra environment. */
    fun scriptIntent(script: String, background: Boolean = true, packageName: String = TERMUX_PACKAGE): Intent = Intent(RUN_COMMAND_ACTION).apply {
        `package` = packageName
        putExtra(RUN_COMMAND_PATH, BASH_PATH)
        putExtra(RUN_COMMAND_ARGUMENTS, arrayOf("-c", script))
        putExtra(RUN_COMMAND_WORKDIR, HOME_PATH)
        putExtra(RUN_COMMAND_BACKGROUND, background)
        putExtra(RUN_COMMAND_SESSION_ACTION, "0")
    }

    fun stopIntent(packageName: String = TERMUX_PACKAGE): Intent = Intent(RUN_COMMAND_ACTION).apply {
        `package` = packageName
        putExtra(RUN_COMMAND_PATH, "/data/data/com.termux/files/usr/bin/pkill")
        putExtra(RUN_COMMAND_ARGUMENTS, arrayOf("-f", "opencode serve"))
        putExtra(RUN_COMMAND_BACKGROUND, true)
    }

    fun shellQuote(value: String): String = "'" + value.replace("'", "'\\''") + "'"

    /** Random password for the local OpenCode server, URL-safe and long enough to resist guessing. */
    fun randomPassword(): String {
        val buf = ByteArray(32)
        SecureRandom().nextBytes(buf)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(buf)
    }
}

/** Device side: detects Termux, sends RUN_COMMAND and installs a pinned APK with PackageInstaller. */
object Termux {
    fun isInstalled(context: Context): Boolean = runCatching {
        context.packageManager.getPackageInfo(TermuxBootstrap.TERMUX_PACKAGE, 0)
        true
    }.getOrDefault(false)

    fun script(context: Context): String = context.assets.open(TermuxBootstrap.ASSET).bufferedReader().use { it.readText() }

    fun openTermux(context: Context): Boolean {
        val launch = context.packageManager.getLaunchIntentForPackage(TermuxBootstrap.TERMUX_PACKAGE)
        if (launch != null) {
            return runCatching {
                context.startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                true
            }.getOrDefault(false)
        }
        return runCatching {
            context.startActivity(
                Intent(Intent.ACTION_VIEW, Uri.parse("https://f-droid.org/packages/com.termux/"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
            true
        }.getOrDefault(false)
    }

    fun startServer(context: Context, password: String): Boolean = runCatching {
        val intent = TermuxBootstrap.runCommandIntent(script(context), password).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
        true
    }.getOrDefault(false)

    fun stopServer(context: Context): Boolean = runCatching {
        context.startActivity(TermuxBootstrap.stopIntent().addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    }.getOrDefault(false)

    fun wakeLock(context: Context): Closeable {
        val pm = context.getSystemService(PowerManager::class.java)
        val lock = pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "maxos:gateway")?.apply {
            setReferenceCounted(false)
            acquire(30_000)
        }
        return Closeable { runCatching { lock?.takeIf { it.isHeld }?.release() } }
    }

    fun pinnedApkSha256(): String = BuildConfig.TERMUX_APK_SHA256.trim().lowercase()

    /** Verifies a user-picked Termux APK against the build's pinned hash, then starts PackageInstaller. */
    fun installApk(context: Context, bytes: ByteArray): Boolean {
        if (!TermuxBootstrap.verifyApk(bytes, pinnedApkSha256())) return false
        return runCatching {
            val installer = context.packageManager.packageInstaller
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
            params.setSize(bytes.size.toLong())
            val id = installer.createSession(params)
            installer.openSession(id).use { session ->
                session.openWrite("base.apk", 0, bytes.size.toLong()).use { out ->
                    out.write(bytes)
                    session.fsync(out)
                }
                val intent = Intent(context.packageName + ".INSTALL_RESULT")
                val pending = android.app.PendingIntent.getBroadcast(context, id, intent, pendingFlags())
                session.commit(pending.intentSender)
            }
            true
        }.getOrDefault(false)
    }

    private fun pendingFlags(): Int = android.app.PendingIntent.FLAG_UPDATE_CURRENT or
        if (Build.VERSION.SDK_INT >= 31) android.app.PendingIntent.FLAG_MUTABLE else 0

    /** Registers a short-lived receiver for the installer result; returns an unregister handle. */
    fun registerInstallListener(context: Context, onDone: (Boolean) -> Unit): Closeable {
        val receiver = object : android.content.BroadcastReceiver() {
            override fun onReceive(c: Context?, intent: Intent?) {
                val status = intent?.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
                onDone(status == PackageInstaller.STATUS_SUCCESS)
                runCatching { context.unregisterReceiver(this) }
            }
        }
        val filter = android.content.IntentFilter(context.packageName + ".INSTALL_RESULT")
        ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        return Closeable { runCatching { context.unregisterReceiver(receiver) } }
    }
}
