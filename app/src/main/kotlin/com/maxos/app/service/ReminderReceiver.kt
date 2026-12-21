package com.maxos.app.service

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.KeyguardManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.location.LocationManager
import android.media.AudioAttributes
import android.media.AudioManager
import android.os.Build
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import com.maxos.app.R
import com.maxos.app.core.AgentStateHolder
import com.maxos.app.skills.NeedsAccess
import com.maxos.app.skills.Reminder
import com.maxos.app.skills.ReminderClock
import com.maxos.app.skills.ReminderStore
import com.maxos.app.skills.need
import com.maxos.app.storage.reminderStore
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.coroutines.resume
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

/** Alarms and arrival alerts that reach [ReminderReceiver] even when Max OS isn't running. */
class AndroidReminderClock(private val context: Context) : ReminderClock {
    private val alarms = context.getSystemService(AlarmManager::class.java)
    private val locations = context.getSystemService(LocationManager::class.java)

    @SuppressLint("MissingPermission")
    override fun schedule(r: Reminder) {
        val time = r.time
        if (time != null) {
            val at = time.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
            if (Build.VERSION.SDK_INT < 31 || alarms.canScheduleExactAlarms()) {
                alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, intent(r))
            } else {
                alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, intent(r))
            }
            return
        }
        context.need(Manifest.permission.ACCESS_FINE_LOCATION, "Location")
        if (Build.VERSION.SDK_INT >= 29) context.need(Manifest.permission.ACCESS_BACKGROUND_LOCATION, "Location all the time")
        val p = reminderStore(context).place(r.place.orEmpty()) ?: return
        locations.addProximityAlert(p.lat, p.lng, RADIUS_M, -1, intent(r))
    }

    override fun cancel(r: Reminder) {
        alarms.cancel(intent(r))
        runCatching { locations.removeProximityAlert(intent(r)) }
    }

    @SuppressLint("MissingPermission")
    override suspend fun here(): Pair<Double, Double>? {
        context.need(Manifest.permission.ACCESS_FINE_LOCATION, "Location")
        val providers = listOf(if (Build.VERSION.SDK_INT >= 31) LocationManager.FUSED_PROVIDER else LocationManager.GPS_PROVIDER, LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
        val provider = providers.firstOrNull { runCatching { locations.isProviderEnabled(it) }.getOrDefault(false) } ?: return null
        return withTimeoutOrNull(12_000) {
            suspendCancellableCoroutine { c ->
                LocationManagerCompat.getCurrentLocation(locations, provider, null as android.os.CancellationSignal?, ContextCompat.getMainExecutor(context)) {
                    if (c.isActive) c.resume(it?.let { l -> l.latitude to l.longitude })
                }
            }
        }
    }

    // Mutable because Android adds whether the user entered or left. It names our own class, so nobody else can receive it.
    private fun intent(r: Reminder) = PendingIntent.getBroadcast(
        context,
        r.id,
        Intent(context, ReminderReceiver::class.java).setAction(ReminderReceiver.FIRE).putExtra(ReminderReceiver.ID, r.id),
        PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
    )

    private companion object {
        const val RADIUS_M = 150f
    }
}

/** A reminder is due, or the phone restarted and alarms must be set again. */
class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val store = reminderStore(context)
        if (intent.action != FIRE) {
            rescheduleAll(context)
            return
        }
        val r = store.all.firstOrNull { it.id == intent.getIntExtra(ID, 0) } ?: return
        if (r.place != null && intent.getBooleanExtra(LocationManager.KEY_PROXIMITY_ENTERING, true) == r.leaving) return
        val now = LocalDateTime.now()
        if (r.time?.let { it > now } == true) return
        val next = r.next(now)
        store.replace(r.id, next)
        if (next == null) {
            AndroidReminderClock(context).cancel(r)
        } else if (next.time != null) {
            AndroidReminderClock(context).schedule(next)
        }
        deliver(context, r)
    }

    private fun deliver(context: Context, r: Reminder) {
        val due = MaxOsForegroundService.dueIntent(context, r.text, r.act)
        val inSession = AgentStateHolder.state.value.active
        notify(context, r, due)
        if (context.getSystemService(KeyguardManager::class.java).isDeviceLocked || r.act) return
        if (inSession) {
            context.startService(due)
            return
        }
        val audible = context.getSystemService(AudioManager::class.java).ringerMode == AudioManager.RINGER_MODE_NORMAL
        if (!audible) return
        val pending = goAsync()
        CoroutineScope(Dispatchers.Main).launch {
            withTimeoutOrNull(9_000) { speak(context.applicationContext, "Reminder: ${r.text}") }
            pending.finish()
        }
    }

    private fun notify(context: Context, r: Reminder, due: Intent) {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Reminders", NotificationManager.IMPORTANCE_HIGH))
        val tap = PendingIntent.getForegroundService(context, r.id, due, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_CANCEL_CURRENT or PendingIntent.FLAG_ONE_SHOT)
        val n = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_max)
            .setColor(context.getColor(R.color.ember))
            .setContentTitle(if (r.act) "Time to: ${r.text}" else r.text)
            .setContentText(if (r.act) "Tap to review this task with Max." else "Tap to talk to Max about it.")
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setContentIntent(tap)
            .setAutoCancel(true)
            .build()
        nm.notify(BASE_ID + r.id, n)
    }

    private suspend fun speak(context: Context, text: String) = suspendCancellableCoroutine { c ->
        var tts: TextToSpeech? = null
        fun finish() {
            tts?.shutdown()
            if (c.isActive) c.resume(Unit)
        }
        tts = TextToSpeech(context) { status ->
            if (status != TextToSpeech.SUCCESS) return@TextToSpeech finish()
            tts?.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION_EVENT).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(id: String?) = Unit
                override fun onDone(id: String?) = finish()

                @Deprecated("Deprecated in Java")
                override fun onError(id: String?) = finish()
            })
            tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "reminder")
        }
        c.invokeOnCancellation { tts.shutdown() }
    }

    companion object {
        const val FIRE = "com.maxos.app.REMINDER"
        const val ID = "id"
        private const val CHANNEL = "reminders"
        private const val BASE_ID = 1_000

        fun rescheduleAll(context: Context) {
            val clock = AndroidReminderClock(context)
            reminderStore(context).all.forEach {
                try {
                    clock.schedule(it)
                } catch (e: NeedsAccess) {
                    // Location was turned off; Settings shows it as missing.
                }
            }
        }
    }
}
