package com.maxos.app.skills

import android.Manifest
import android.annotation.SuppressLint
import android.app.ActivityManager
import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.telecom.TelecomManager
import android.telephony.SmsManager
import androidx.core.content.ContextCompat
import com.maxos.app.access.MaxOsAccessibilityService
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Throws [NeedsAccess] unless [permission] is granted. [name] is what the Settings page calls it. */
fun Context.need(permission: String, name: String) {
    if (ContextCompat.checkSelfPermission(this, permission) != PackageManager.PERMISSION_GRANTED) throw NeedsAccess(name)
}

/** Android only lets an app on screen, or one with accessibility on, open other apps. */
fun Context.openActivity(intent: Intent): Boolean {
    val me = ActivityManager.RunningAppProcessInfo().also(ActivityManager::getMyMemoryState)
    val from = MaxOsAccessibilityService.instance.value
        ?: takeIf { me.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND }
        ?: return false
    return try {
        from.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    } catch (e: ActivityNotFoundException) {
        false
    }
}

class AndroidPhoneApps(private val context: Context) : PhoneApps {
    override suspend fun people(name: String): List<Person> = withContext(Dispatchers.IO) {
        context.need(Manifest.permission.READ_CONTACTS, "Contacts")
        val uri = Uri.withAppendedPath(Phone.CONTENT_FILTER_URI, Uri.encode(name))
        val out = ArrayList<Person>()
        context.contentResolver.query(uri, arrayOf(Phone.DISPLAY_NAME, Phone.NUMBER, Phone.TYPE, Phone.LABEL), null, null, null)?.use { c ->
            while (c.moveToNext()) {
                val kind = Phone.getTypeLabel(context.resources, c.getInt(2), c.getString(3)).toString().lowercase()
                out += Person(c.getString(0) ?: continue, c.getString(1) ?: continue, kind)
            }
        }
        out.distinctBy { it.name to it.number.filter(Char::isDigit) }
    }

    override suspend fun events(from: LocalDateTime, to: LocalDateTime): List<Event> = withContext(Dispatchers.IO) {
        context.need(Manifest.permission.READ_CALENDAR, "Calendar")
        val uri = CalendarContract.Instances.CONTENT_URI.buildUpon().also {
            ContentUris.appendId(it, from.millis())
            ContentUris.appendId(it, to.millis())
        }.build()
        val cols = arrayOf(
            CalendarContract.Instances.TITLE,
            CalendarContract.Instances.BEGIN,
            CalendarContract.Instances.END,
            CalendarContract.Instances.ALL_DAY,
            CalendarContract.Instances.EVENT_LOCATION
        )
        val out = ArrayList<Event>()
        context.contentResolver.query(uri, cols, "${CalendarContract.Instances.VISIBLE} = 1", null, CalendarContract.Instances.BEGIN)?.use { c ->
            while (c.moveToNext()) {
                val allDay = c.getInt(3) == 1
                // All-day events are stored in UTC.
                val zone = if (allDay) ZoneOffset.UTC else ZoneId.systemDefault()
                fun at(i: Int) = LocalDateTime.ofInstant(Instant.ofEpochMilli(c.getLong(i)), zone)
                out += Event(c.getString(0) ?: "(no title)", at(1), at(2), allDay, c.getString(4).orEmpty())
            }
        }
        // All-day instances of neighbouring days can overlap the window in UTC.
        out.filter { !it.allDay || (it.start < to && it.end > from) }
    }

    override suspend fun addEvent(event: Event): EventWrite = withContext(Dispatchers.IO) {
        context.need(Manifest.permission.READ_CALENDAR, "Calendar")
        context.need(Manifest.permission.WRITE_CALENDAR, "Calendar")
        val writable = "${CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL} >= ${CalendarContract.Calendars.CAL_ACCESS_CONTRIBUTOR} AND ${CalendarContract.Calendars.VISIBLE} = 1"
        val calendar = context.contentResolver.query(
            CalendarContract.Calendars.CONTENT_URI,
            arrayOf(CalendarContract.Calendars._ID),
            writable,
            null,
            "${CalendarContract.Calendars.IS_PRIMARY} DESC"
        )?.use { if (it.moveToFirst()) it.getLong(0) else null } ?: return@withContext EventWrite.UNAVAILABLE
        val values = ContentValues().apply {
            put(CalendarContract.Events.CALENDAR_ID, calendar)
            put(CalendarContract.Events.TITLE, event.title)
            put(CalendarContract.Events.EVENT_LOCATION, event.place)
            put(CalendarContract.Events.ALL_DAY, if (event.allDay) 1 else 0)
            put(CalendarContract.Events.EVENT_TIMEZONE, if (event.allDay) "UTC" else ZoneId.systemDefault().id)
            val zone = if (event.allDay) ZoneOffset.UTC else ZoneId.systemDefault()
            put(CalendarContract.Events.DTSTART, event.start.atZone(zone).toInstant().toEpochMilli())
            put(CalendarContract.Events.DTEND, event.end.atZone(zone).toInstant().toEpochMilli())
        }
        val uri = context.contentResolver.insert(CalendarContract.Events.CONTENT_URI, values)
            ?: return@withContext EventWrite.UNKNOWN
        // Check the exact inserted record, including its calendar and time zone.
        val columns = values.keySet().toTypedArray()
        val verified = context.contentResolver.query(uri, columns, null, null, null)?.use { cursor ->
            cursor.moveToFirst() && columns.indices.all { i ->
                cursor.getString(i).orEmpty() == values.getAsString(columns[i]).orEmpty()
            }
        } == true
        if (verified) EventWrite.VERIFIED else EventWrite.UNKNOWN
    }

    override suspend fun text(number: String, message: String): Boolean {
        context.need(Manifest.permission.SEND_SMS, "Text messages")
        @Suppress("DEPRECATION")
        val sms = if (Build.VERSION.SDK_INT >= 31) context.getSystemService(SmsManager::class.java) else SmsManager.getDefault()
        val parts = sms.divideMessage(message)
        if (parts.isNullOrEmpty()) return false
        val progress = SmsProgress(parts.size)
        val action = "com.maxos.app.SMS_SENT.${UUID.randomUUID()}"
        val sent = CompletableDeferred<Boolean>()
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, i: Intent?) {
                val part = i?.getIntExtra("part", -1) ?: return
                progress.record(part, resultCode == android.app.Activity.RESULT_OK)?.let { sent.complete(it) }
            }
        }
        ContextCompat.registerReceiver(context, receiver, IntentFilter(action), ContextCompat.RECEIVER_NOT_EXPORTED)
        return try {
            val reports = ArrayList(
                parts.indices.map { part ->
                    val receipt = Intent(action).setPackage(context.packageName).putExtra("part", part)
                    PendingIntent.getBroadcast(context, part, receipt, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_ONE_SHOT)
                }
            )
            sms.sendMultipartTextMessage(number, null, parts, reports, null)
            withTimeoutOrNull(SEND_WAIT_MS) { sent.await() } ?: false
        } finally {
            context.unregisterReceiver(receiver)
        }
    }

    @SuppressLint("MissingPermission")
    override fun call(number: String) {
        context.need(Manifest.permission.CALL_PHONE, "Phone calls")
        context.getSystemService(TelecomManager::class.java).placeCall(Uri.fromParts("tel", number, null), null)
    }

    override fun alarm(hour: Int, minute: Int, days: List<Int>, label: String) = context.openActivity(
        Intent(AlarmClock.ACTION_SET_ALARM)
            .putExtra(AlarmClock.EXTRA_HOUR, hour)
            .putExtra(AlarmClock.EXTRA_MINUTES, minute)
            .putExtra(AlarmClock.EXTRA_MESSAGE, label)
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
            .apply { if (days.isNotEmpty()) putIntegerArrayListExtra(AlarmClock.EXTRA_DAYS, ArrayList(days)) }
    )

    override fun timer(seconds: Int, label: String) = context.openActivity(
        Intent(AlarmClock.ACTION_SET_TIMER)
            .putExtra(AlarmClock.EXTRA_LENGTH, seconds)
            .putExtra(AlarmClock.EXTRA_MESSAGE, label)
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
    )

    override fun navigate(place: String, mode: String): Boolean {
        val m = mapOf("walk" to "w", "bike" to "b")[mode] ?: "d"
        val q = Uri.encode(place)
        return context.openActivity(Intent(Intent.ACTION_VIEW, Uri.parse("google.navigation:q=$q&mode=$m"))) ||
            context.openActivity(Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=$q")))
    }

    private fun LocalDateTime.millis() = atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

    private companion object {
        const val SEND_WAIT_MS = 10_000L
    }
}
